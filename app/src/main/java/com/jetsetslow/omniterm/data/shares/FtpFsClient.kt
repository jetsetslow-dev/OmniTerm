package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.SftpFile
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply

/**
 * FTP client over commons-net. The logged-in control connection is cached across calls (login is
 * the slow part) behind a [Mutex]; a dead connection is rebuilt once per call. Anonymous shares
 * log in as `anonymous`. Transfers always run in binary mode over passive data connections
 * (passive works through NAT/mobile networks where active FTP can't).
 *
 * [route] is the way to the share now ([ShareRoute.now]): through its tunnel, the control and data
 * connections all go through it, and active mode is refused ([ShareTunnelSockets.connectFtp]).
 */
class FtpFsClient(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
    private val anonymous: Boolean,
    private val route: ShareRoute = ShareRoute.DIRECT,
) : RemoteFsClient {

    private val lock = Mutex()
    private var ftp: FTPClient? = null

    // One pooled transfer connection, reused across calls on this instance until it fails (the
    // login round-trips were most of a small transfer's cost). Serialized by [transferLock]:
    // an FTP control channel cannot multiplex, so transfers on one client never overlapped
    // safely anyway; separate client instances still transfer in parallel.
    private val transferLock = Mutex()
    @Volatile private var pooledTransferFtp: FTPClient? = null

    /**
     * The data stream of the transfer in flight, if any. commons-net hands it out wrapped and
     * does not track it, so dropping the control socket alone cannot wake a copy loop blocked
     * reading/writing it during an outage — cancel/close must close this stream itself.
     */
    @Volatile private var activeDataStream: Closeable? = null

    /**
     * Counts cancels and closes. A stop raises it before it looks for [activeDataStream], and a
     * transfer publishes its stream before it reads it ([publish]), so whichever comes second
     * always sees the other: no transfer starts copying on a stream nobody will close.
     */
    private val stops = AtomicInteger()

    /** Makes [stream] the one a stop closes; fails if a stop came since the transfer began at [stopsAtStart]. */
    private fun publish(stream: Closeable, stopsAtStart: Int) {
        activeDataStream = stream
        if (stops.get() != stopsAtStart) {
            runCatching { stream.close() }
            throw IOException("cancelled")
        }
    }

    private fun connectLocked(): FTPClient {
        ftp?.let { existing ->
            if (existing.isConnected && runCatching { existing.sendNoOp() }.getOrDefault(false)) return existing
        }
        teardownLocked()
        return dial().also { ftp = it }
    }

    /**
     * Fresh logged-in binary/passive connection; the socket never outlives a failed setup step.
     * UTF-8 is asked for first (see [negotiateFtpUtf8]); a server that refuses OPTS UTF8 gets
     * one redial in its own default encoding, so its listing bytes are decoded as it sends
     * them instead of being forced through UTF-8 anyway.
     */
    private fun dial(): FTPClient {
        var utf8 = true
        while (true) {
            val client = FTPClient()
            // Set before connect: commons-net builds its control readers then, so changing
            // the encoding afterwards would not change how replies are decoded.
            client.controlEncoding = if (utf8) "UTF-8" else FTP.DEFAULT_CONTROL_ENCODING
            client.connectTimeout = route.connectTimeoutMs
            client.defaultTimeout = 15_000
            ShareTunnelSockets.connectFtp(client, host, if (port > 0) port else 21, route)
            try {
                client.soTimeout = 30_000
                if (!FTPReply.isPositiveCompletion(client.replyCode)) {
                    throw IOException("FTP server refused connection: ${client.replyString?.trim()}")
                }
                val user = if (anonymous || username.isBlank()) "anonymous" else username
                val pass = if (anonymous || username.isBlank()) "guest@omniterm.app" else password
                if (!client.login(user, pass)) {
                    throw IOException("FTP login failed: ${client.replyString?.trim()}")
                }
                if (utf8 && !negotiateFtpUtf8(client)) {
                    runCatching { client.disconnect() }
                    utf8 = false
                    continue
                }
                client.enterLocalPassiveMode()
                if (!client.setFileType(FTP.BINARY_FILE_TYPE)) throw IOException("FTP server rejected binary mode.")
                return client
            } catch (e: Exception) {
                runCatching { client.disconnect() }
                throw e
            }
        }
    }

    private fun teardownLocked() {
        ftp?.let { c ->
            runCatching { if (c.isConnected) c.logout() }
            runCatching { if (c.isConnected) c.disconnect() }
        }
        ftp = null
    }

    /**
     * [retryOnDeadTransport] must be false for mkdir/rename/delete, mirroring SMB: an ambiguous
     * failure (the server acted, then the transport died before the reply) retried would surface
     * a misleading already-exists / not-found, and a multi-step recursive delete retried from
     * the top would fail on the entries it already removed. Only idempotent reads retry once,
     * on a dead transport only.
     */
    private suspend fun <T> withFtp(retryOnDeadTransport: Boolean = true, block: (FTPClient) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            var attempt = 0
            while (true) {
                val client = connectLocked()
                try {
                    return@withLock block(client)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Data-connection failures leave the control channel in an undefined state, so
                    // always rebuild; retry only when the transport itself died mid-command.
                    val transportDead = !client.isConnected
                    teardownLocked()
                    if (retryOnDeadTransport && transportDead && attempt++ < 1) continue
                    throw e
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IllegalStateException("unreachable")
        }
    }

    /**
     * Transfers run on their own pooled connection, kept separate from [withFtp]'s control
     * channel: FTP can't multiplex one control channel, so going through [withFtp]'s lock would
     * park every directory listing behind a long download/upload. The pooled connection is
     * reused across calls until it fails — a failed transfer tears it down and the next call
     * redials. No retry either — the caller-owned streams are already partially written/consumed
     * when a transfer dies, and re-running [block] would silently duplicate downloaded bytes or
     * upload only the leftover tail.
     */
    private suspend fun <T> withTransferFtp(block: (FTPClient) -> T): T = withContext(Dispatchers.IO) {
        transferLock.withLock {
            val client = pooledTransferFtp?.takeIf { existing ->
                existing.isConnected && runCatching { existing.sendNoOp() }.getOrDefault(false)
            } ?: dial().also { pooledTransferFtp = it }
            try {
                block(client)
            } catch (e: Exception) {
                teardownTransfer(client)
                throw e
            } catch (e: Error) {
                teardownTransfer(client)
                throw e
            }
        }
    }

    private fun teardownTransfer(client: FTPClient) {
        if (pooledTransferFtp === client) pooledTransferFtp = null
        runCatching { if (client.isConnected) client.logout() }
        runCatching { if (client.isConnected) client.disconnect() }
    }

    /** Fail with the server's own reply text instead of a boolean, so the UI can show a reason. */
    private fun FTPClient.check(ok: Boolean, action: String) {
        if (!ok) throw IOException("FTP $action failed: ${replyString?.trim().orEmpty().ifBlank { "no server reply" }}")
    }

    override suspend fun home(): String = withFtp { it.printWorkingDirectory() ?: "/" }

    override suspend fun list(path: String): List<SftpFile> = withFtp { client ->
        val files = client.listFiles(path.ifBlank { "/" })
            ?: throw IOException("FTP list failed: ${client.replyString?.trim()}")
        files
            .filter { it.name != "." && it.name != ".." }
            .map { f ->
                val modMillis = f.timestamp?.timeInMillis ?: 0L
                SftpFile(
                    name = f.name,
                    isDirectory = f.isDirectory,
                    size = if (f.isDirectory) 0L else f.size.coerceAtLeast(0L),
                    modDate = formatFsDate(modMillis),
                    modTimeSeconds = modMillis / 1000,
                    // commons-net types a symlink as SYMBOLIC_LINK_TYPE (from MLSD's
                    // OS.unix=symlink fact or a LIST 'l' permission string), so a link to a
                    // folder still reports isDirectory == false here.
                    isSymbolicLink = f.isSymbolicLink(),
                )
            }
    }

    override suspend fun mkdir(path: String) {
        withFtp(retryOnDeadTransport = false) { it.check(it.makeDirectory(path), "mkdir") }
    }

    override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) {
        withFtp(retryOnDeadTransport = false) { it.check(it.rename(oldPath, newPath), "rename") }
    }

    override suspend fun delete(path: String, isDirectory: Boolean) {
        withFtp(retryOnDeadTransport = false) { client ->
            if (!isDirectory) {
                // A file, or a symlink (the VM deletes links with isDirectory == false):
                // DELE removes the link itself on servers that report symlinks via MLSD/LIST.
                client.check(client.deleteFile(path), "delete")
                return@withFtp
            }
            // Recursive folder delete: RMD refuses a non-empty directory, so walk the tree
            // depth-first. A symlink child is unlinked with DELE, never descended into.
            fun deleteTree(dirPath: String, depth: Int) {
                if (depth > 40) throw IOException("Folder nesting too deep (>40) — aborting delete of \"$path\".")
                val children = client.listFiles(dirPath.ifBlank { "/" })
                    ?: throw IOException("FTP list failed: ${client.replyString?.trim()}")
                for (child in children) {
                    if (child.name == "." || child.name == "..") continue
                    val childPath = if (dirPath.endsWith("/")) dirPath + child.name else "$dirPath/${child.name}"
                    when {
                        child.isSymbolicLink() -> client.check(client.deleteFile(childPath), "delete")
                        child.isDirectory -> deleteTree(childPath, depth + 1)
                        else -> client.check(client.deleteFile(childPath), "delete")
                    }
                }
                client.check(client.removeDirectory(dirPath), "rmdir")
            }
            deleteTree(path, 0)
        }
    }

    /**
     * The followed size via MLST where the server reports one for a link's target; null when it
     * reports none (many servers answer MLST for a symlink with the link's own facts/size 0).
     */
    override suspend fun followedSize(path: String): Long? = withFtp { client ->
        runCatching { client.mlistFile(path)?.size?.takeIf { it > 0L } }.getOrNull()
    }

    /** Whether MLST's entry for [path] is a directory; null when the server cannot say. */
    override suspend fun followedIsDirectory(path: String): Boolean? = withFtp { client ->
        runCatching { client.mlistFile(path)?.isDirectory }.getOrNull()
    }

    override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long =
        withTransferFtp { client ->
            val stopsAtStart = stops.get()
            val total = runCatching { client.mlistFile(path)?.size ?: 0L }.getOrDefault(0L)
            val input = client.retrieveFileStream(path)
                ?: throw IOException("FTP download failed: ${client.replyString?.trim()}")
            try {
                publish(input, stopsAtStart)
                val copied = input.use { copyWithProgress(it, output, total, onProgress) }
                client.check(client.completePendingCommand(), "download")
                copied
            } finally {
                if (activeDataStream === input) activeDataStream = null
            }
        }

    override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) {
        withTransferFtp { client ->
            val stopsAtStart = stops.get()
            val out = client.storeFileStream(path)
                ?: throw IOException("FTP upload failed: ${client.replyString?.trim()}")
            try {
                publish(out, stopsAtStart)
                out.use { copyWithProgress(input, it, totalBytes, onProgress) }
                client.check(client.completePendingCommand(), "upload")
            } finally {
                if (activeDataStream === out) activeDataStream = null
            }
        }
    }

    override fun close() {
        stops.incrementAndGet()
        runCatching { activeDataStream?.close() }
        teardownLocked()
        pooledTransferFtp?.let { client ->
            pooledTransferFtp = null
            runCatching { if (client.isConnected) client.logout() }
            runCatching { if (client.isConnected) client.disconnect() }
        }
    }

    override fun cancelActiveTransfers() {
        // Dropping the control connection wakes a transfer still waiting for the server's reply;
        // closing the data stream wakes one that is copying (see [stops] for the time between).
        stops.incrementAndGet()
        runCatching { pooledTransferFtp?.disconnect() }
        runCatching { activeDataStream?.close() }
    }
}

/**
 * Asks [client]'s server for UTF-8 names (RFC 2640 OPTS UTF8 ON) before any listing: true
 * when it agreed, so the UTF-8 control encoding set before connecting stands. A refusal —
 * any non-completion reply, or the command failing outright — is false, and the caller
 * redials in the server's default encoding rather than forcing UTF-8 on a server that
 * does not speak it. [client] must already be connected and logged in.
 */
internal fun negotiateFtpUtf8(client: FTPClient): Boolean =
    runCatching {
        client.sendCommand("OPTS UTF8 ON")
        FTPReply.isPositiveCompletion(client.replyCode)
    }.getOrDefault(false)

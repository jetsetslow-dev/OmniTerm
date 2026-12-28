package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Protocol-agnostic remote filesystem operations, so the Shares browser and the cross-endpoint
 * copy/paste engine work identically over SFTP, SMB, FTP and WebDAV. Paths are absolute,
 * "/"-separated, from the endpoint's root (for SMB: the root of the connected share).
 *
 * Implementations may cache an authenticated connection between calls; callers own the instance
 * and must [close] it when the browsing session or transfer ends.
 */
interface RemoteFsClient : Closeable {
    /** Directory to start browsing at when the caller has no better idea. */
    suspend fun home(): String
    suspend fun list(path: String): List<SftpFile>
    suspend fun mkdir(path: String)
    suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean = false)
    suspend fun delete(path: String, isDirectory: Boolean)
    /** Stream the remote file into [output]; returns bytes copied. Does not close [output]. */
    suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)? = null): Long
    /** Stream [input] to the remote path, overwriting. Does not close [input]. */
    suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)? = null)
    /** Interrupt blocking transfer I/O promptly; metadata clients may fall back to [close]. */
    fun cancelActiveTransfers() { close() }
    override fun close() {}

    /**
     * The size of what [path] points at when it is followed through a symbolic link, for sizing
     * a cross-endpoint copy of a link-to-file (a listing reports the link's own size — the target
     * path's length on SFTP). Null when this protocol cannot stat through the link cheaply; the
     * copy then proceeds without a source-size check (the destination size is still verified).
     */
    suspend fun followedSize(path: String): Long? = null

    /**
     * Whether [path], followed through a symbolic link, is a directory. Distinguishes a
     * link-to-file (copied as content) from a link-to-folder (skipped and reported) when the
     * listing alone cannot — SFTP and FTP listings report links as neither file nor folder.
     * Null when unknown: a copy attempt then surfaces the protocol's own error for a folder.
     */
    suspend fun followedIsDirectory(path: String): Boolean? = null

    /**
     * Whether paths into this client carry listing entries' names in encoded segment form
     * ([SftpFile.encodedName] — WebDAV's %2F flat names) and must be rebuilt that way, rather
     * than from the decoded display name. Cross-endpoint copies use it to pick each side's
     * segment form.
     */
    val pathSegmentsAreEncoded: Boolean get() = false
}

/** Thrown for protocols we can save/test but not browse (NFS, CUSTOM). */
class UnsupportedShareProtocolException(protocol: String) :
    UnsupportedOperationException("Browsing $protocol shares isn't supported yet — SMB, FTP, SFTP and WebDAV are.")

object ShareClients {
    /**
     * Build a client for [share] with credentials already resolved (profile lookup + decryption is
     * the caller's job). For SMB the first segment of [NetworkShareEntity.sharePath] is the share
     * name; everything after it is just a starting directory (see [startPath]). [route] is the way
     * to it now ([ShareRoute.now]); every protocol follows it, SFTP through its SSH session.
     */
    fun forShare(share: NetworkShareEntity, username: String, password: String, route: ShareRoute = ShareRoute.DIRECT): RemoteFsClient =
        when (share.protocol.uppercase(Locale.ROOT)) {
            "SMB" -> SmbFsClient(
                host = share.address,
                port = share.port,
                shareName = smbShareName(share)
                    ?: throw IllegalArgumentException("SMB needs a share name — set Share/path (e.g. \"Public\")."),
                domain = share.workgroup,
                username = username,
                password = password,
                anonymous = share.anonymous,
                route = route,
            )
            "FTP" -> FtpFsClient(share.address, share.port, username, password, share.anonymous, route)
            "WEBDAV" -> WebDavFsClient(
                host = share.address,
                port = share.port,
                https = share.useHttps,
                username = username,
                password = password,
                anonymous = share.anonymous,
                route = route,
            )
            "SFTP" -> JschSftp(route.ssh(sftpCredentials(share, username, password)))
            else -> throw UnsupportedShareProtocolException(share.protocol)
        }

    /** An SFTP share's SSH login by user and password, without its route ([ShareRoute.ssh] adds it). */
    fun sftpCredentials(share: NetworkShareEntity, username: String, password: String): SshCredentials =
        SshCredentials(share.address, share.port, username, password = password)

    /** Directory the browser should open first; falls back to the client's [RemoteFsClient.home]. */
    suspend fun startPath(share: NetworkShareEntity, client: RemoteFsClient): String {
        val configured = share.sharePath.trim('/')
        return when (share.protocol.uppercase(Locale.ROOT)) {
            // First segment is the share name and already consumed by the connection.
            "SMB" -> "/" + configured.split('/').drop(1).filter { it.isNotEmpty() }.joinToString("/")
            // The configured path is plain typed provenance: escape literal % per segment so
            // the encoding-aware client sends it as itself (never a decoded lookalike).
            "WEBDAV" -> if (configured.isBlank()) {
                client.home()
            } else {
                "/" + configured.split('/').filter { it.isNotEmpty() }
                    .joinToString("/") { it.replace("%", "%25") }
            }
            else -> if (configured.isBlank()) client.home() else "/$configured"
        }
    }

    fun smbShareName(share: NetworkShareEntity): String? =
        share.sharePath.trim('/').split('/').firstOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * Per-thread, because [SimpleDateFormat] is not thread-safe and this formatter is shared by the FTP,
 * SMB and WebDAV listing parsers. Those run on the IO dispatcher and genuinely overlap — two shares
 * browsed at once, or a listing while a transfer refreshes — and a concurrently used SimpleDateFormat
 * does not merely interleave: its internal calendar is shared mutable state, so it emits dates
 * belonging to the other thread's entry or throws out of the number formatter.
 */
private val fsModDateFormat = ThreadLocal.withInitial {
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
}

internal fun formatFsDate(epochMillis: Long): String =
    if (epochMillis <= 0L) "" else fsModDateFormat.get()!!.format(Date(epochMillis))

/**
 * Pump [input] into [output] with the same throttled progress cadence JschSftp uses (every 64 KiB
 * or 150 ms), so transfer rows update smoothly without flooding the main thread.
 */
internal fun copyWithProgress(
    input: InputStream,
    output: OutputStream,
    totalBytes: Long,
    onProgress: ((Long, Long) -> Unit)?,
    isCancelled: () -> Boolean = { false },
): Long {
    onProgress?.invoke(0L, totalBytes)
    val buffer = ByteArray(64 * 1024)
    var copied = 0L
    var lastReportedBytes = 0L
    var lastReportedAt = System.currentTimeMillis()
    while (true) {
        if (isCancelled()) throw IOException("Transfer cancelled")
        val read = input.read(buffer)
        if (read < 0) break
        if (isCancelled()) throw IOException("Transfer cancelled")
        output.write(buffer, 0, read)
        copied += read
        if (isCancelled()) throw IOException("Transfer cancelled")
        if (onProgress != null) {
            val now = System.currentTimeMillis()
            if (copied - lastReportedBytes >= 64 * 1024 || now - lastReportedAt >= 150) {
                lastReportedBytes = copied
                lastReportedAt = now
                onProgress(copied, totalBytes)
            }
        }
    }
    onProgress?.invoke(copied, if (totalBytes > 0) totalBytes else copied)
    return copied
}

/**
 * Whether this entry is the one an operation path's last segment [segment] names. The
 * comparison is DECODED with decoded: when the listing carries an encoded form
 * ([SftpFile.encodedName], WebDAV), [segment] is percent-decoded the same way the listing's
 * [SftpFile.name] was (see decodeWebDavSegment) before comparing — the two sides spell the
 * same segment differently (hex case, `%25` for a literal `%`, a different encoding charset),
 * and raw spellings also match the wrong entry when a name contains a literal `%`. Without
 * an encoded form the plain [SftpFile.name] is compared as is.
 */
internal fun SftpFile.matchesSegment(segment: String): Boolean =
    if (encodedName != null) name == decodeWebDavSegment(segment) else name == segment

/** The waits between tries of [removeStagedFile]: under four seconds in all. */
internal val STAGED_FILE_RETRY_MS = listOf(250L, 500L, 1_000L, 2_000L)

/**
 * Removes the hidden staging file of an upload or copy that did not finish; never throws. Returns
 * true only when the file is confirmed gone (deleted here, or absent from a listing that answered).
 *
 * A server can still hold the aborted upload open for a moment after the phone gives up on it: a
 * WebDAV server then refuses the delete (423 Locked) and, once the upload ends, keeps what it had
 * received. And when the network itself dropped mid-transfer (the SMB network-loss case), neither
 * the delete nor the confirming listing can answer until the connection comes back. So a refused
 * delete — whether the file is still listed or the folder cannot be listed at all — is tried again
 * after each of [retryDelaysMs] instead of giving up at the first unanswerable listing: the retry
 * after the network returns is the one that lands. A caller that gets false must keep the path as
 * known-pending (see the ViewModel's discard path) so a later listing or a background retry can
 * still remove it; the one-hour janitor alone would leave it visible that long.
 */
internal suspend fun RemoteFsClient.removeStagedFile(path: String, retryDelaysMs: List<Long> = STAGED_FILE_RETRY_MS): Boolean {
    val parent = path.substringBeforeLast('/', "").ifEmpty { "/" }
    val name = path.substringAfterLast('/')
    for (wait in listOf(0L) + retryDelaysMs) {
        delay(wait)
        runCatching { delete(path, false) }
        // Only an absent listing confirms the file is gone. A delete CALL succeeding is not
        // enough: protocols differ — SMB delete-on-close defers the unlink until the last open
        // handle closes (an aborted upload's handle can outlive the delete by minutes), and a
        // delete-pending answer makes some servers throw instead. Reporting the earlier
        // "success" here left such staging files confirmed-invented: never pending, never
        // retried, still listed. false (still listed) and null (unlistable now) both retry;
        // exhausting the retries returns false so the caller keeps the path pending.
        val stillListed = runCatching {
            list(parent).any { it.matchesSegment(name) }
        }.getOrNull()
        if (stillListed == false) return true
    }
    return false
}

/** Marker in every staged-transfer sibling name (".<dest>.omniterm-part-<uuid>"). */
internal const val STAGED_FILE_MARKER = ".omniterm-part-"

/** How old a leaked staging file must be before a listing sweep may delete it. */
internal const val STALE_STAGED_FILE_MS = 60 * 60 * 1000L

/** The byte-length ceiling of one entry name on the filesystems these browsers talk to (ext4/NTFS/SMB: 255). */
internal const val MAX_ENTRY_NAME_BYTES = 255

/**
 * The hidden staging sibling name for a file named [destName]: ".<destName>.omniterm-part-<uniqueId>".
 * The total name never exceeds [MAX_ENTRY_NAME_BYTES] UTF-8 bytes: [destName] is truncated at a
 * character boundary to fit the marker suffix, because a many-byte (e.g. CJK) name truncated by
 * characters could still overflow a server's 255-byte component limit once the suffix is added and
 * the transfer would fail on a name the user never typed.
 */
/** [name] cut at a code-point boundary to at most [budgetBytes] UTF-8 bytes. */
internal fun truncateNameToByteBudget(name: String, budgetBytes: Int): String {
    if (budgetBytes <= 0) return ""
    val truncated = StringBuilder()
    var usedBytes = 0
    var index = 0
    while (index < name.length) {
        val codePoint = name.codePointAt(index)
        val charBytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
        if (usedBytes + charBytes > budgetBytes) break
        truncated.appendCodePoint(codePoint)
        usedBytes += charBytes
        index += Character.charCount(codePoint)
    }
    return truncated.toString()
}

internal fun stagedSiblingName(destName: String, uniqueId: String = java.util.UUID.randomUUID().toString()): String {
    val suffix = "$STAGED_FILE_MARKER$uniqueId"
    val budget = MAX_ENTRY_NAME_BYTES - 1 - suffix.toByteArray(Charsets.UTF_8).size
    return ".${truncateNameToByteBudget(destName, budget)}$suffix"
}

/**
 * The staging files among [entries] (already listed from [dir]) that a sweep may delete at
 * [nowMs]: regular files with the staging marker whose last-write time is more than [maxAgeMs]
 * old. An active transfer keeps rewriting its staging file, so its mtime stays fresh; an entry
 * with no usable mtime (0) is never touched, because its age cannot be proved.
 *
 * Commit backups (see [isCommitBackupName]) are NEVER swept, however old: after a process death
 * between the two renames of a stage-commit, the backup may be the only copy of the file, and
 * deleting it would destroy the user's data. Recovery renames it back (see the commit path in
 * AppViewModel); the janitor must never be the thing that removes it.
 */
internal fun staleStagedFilePaths(
    dir: String,
    entries: List<SftpFile>,
    nowMs: Long,
    maxAgeMs: Long = STALE_STAGED_FILE_MS,
): List<String> {
    val parent = dir.ifBlank { "/" }
    return entries
        .filter { entry ->
            !entry.isDirectory &&
                STAGED_FILE_MARKER in entry.name &&
                !isCommitBackupName(entry.name) &&
                entry.modTimeSeconds > 0L &&
                nowMs - entry.modTimeSeconds * 1000L > maxAgeMs
        }
        .map { entry ->
            val segment = entry.encodedName ?: entry.name
            if (parent == "/") "/$segment" else "${parent.trimEnd('/')}/$segment"
        }
}

/**
 * Best-effort sweep of the stale staging files in [entries]: deletes each, ignoring every
 * failure, and never throws — a sweep must not fail or delay the listing it rides along with.
 */
internal suspend fun RemoteFsClient.sweepStaleStagedFiles(dir: String, entries: List<SftpFile>, nowMs: Long = System.currentTimeMillis()) {
    for (path in staleStagedFilePaths(dir, entries, nowMs)) {
        try {
            delete(path, false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Best-effort: one undeletable file never stops the rest, nor the listing.
        }
    }
}

/**
 * The staging files among [entries] (listed from [dir]) whose names are in [knownNames]: staging
 * files this session itself created and already failed to remove (its discard ran while the
 * network was gone). Unlike [staleStagedFilePaths] there is no age requirement — this session
 * knows the transfer that made the file is over, so the next listing of its folder removes it
 * promptly instead of leaving it until the one-hour janitor. Commit backups are still excluded.
 */
internal fun knownStagedFilePaths(dir: String, entries: List<SftpFile>, knownNames: Set<String>): List<String> {
    if (knownNames.isEmpty()) return emptyList()
    val parent = dir.ifBlank { "/" }
    return entries
        .filter { entry ->
            !entry.isDirectory &&
                knownNames.any { entry.matchesSegment(it) } &&
                STAGED_FILE_MARKER in entry.name &&
                !isCommitBackupName(entry.name)
        }
        .map { entry ->
            val segment = entry.encodedName ?: entry.name
            if (parent == "/") "/$segment" else "${parent.trimEnd('/')}/$segment"
        }
}

/** How old an orphaned commit backup must be before a listing may delete it while its destination stands. */
internal const val ORPHAN_COMMIT_BACKUP_SWEEP_MS = 60 * 1000L

/**
 * Commit backups among [entries] (listed from [dir]) that are provably orphaned: the destination
 * they belong to is present in the same listing, so the backup is not the only copy of anything,
 * no commit for that destination is active in this process ([activeDestPaths] holds full paths),
 * and the backup is older than [maxAgeMs]. A backup whose destination is missing is never listed
 * here — [recoverCommitBackups] renames that one back instead. An entry with no usable mtime (0)
 * is kept, like the staging janitor: its age cannot be proved, and a fresh backup may still be
 * the pre-commit copy of a commit this process has not finished recording.
 */
internal fun orphanCommitBackupPaths(
    dir: String,
    entries: List<SftpFile>,
    nowMs: Long,
    activeDestPaths: Set<String>,
    maxAgeMs: Long = ORPHAN_COMMIT_BACKUP_SWEEP_MS,
): List<String> {
    val parent = dir.ifBlank { "/" }
    val present = entries.map { it.name }
    return entries
        .filter { entry ->
            if (entry.isDirectory || entry.modTimeSeconds <= 0L) {
                false
            } else {
                // DEST_PRESENT is exact-embedded-name only (the sole orphan-deletable kind): a
                // longer present name merely sharing the embedded prefix is left listed, never
                // swept — it may be an unrelated neighbour, not proof the destination stands.
                val disposition = commitBackupDisposition(entry.name, present)
                disposition != null &&
                    disposition.kind == CommitBackupDispositionKind.DEST_PRESENT &&
                    (if (parent == "/") "/${disposition.destName}" else "${parent.trimEnd('/')}/${disposition.destName}") !in activeDestPaths &&
                    nowMs - entry.modTimeSeconds * 1000L > maxAgeMs
            }
        }
        .map { entry ->
            val segment = entry.encodedName ?: entry.name
            if (parent == "/") "/$segment" else "${parent.trimEnd('/')}/$segment"
        }
}

// ── Commit backups: the pre-commit copy kept beside the destination ──────────────────────────
// A stage-commit renames the destination aside to a staged sibling carrying ".previous"
// ([commitBackupSiblingName]), installs the staged file, then deletes the backup.
// Both shapes that have existed are recognised:
//   ".<dest>.previous.omniterm-part-<uuid>"   (current construction)
//   ".<dest>.omniterm-part-<uuid>.previous"   (marker, then ".previous" suffix)

private const val COMMIT_BACKUP_PREVIOUS = ".previous"

/**
 * The hidden backup sibling name for the file named [destName]:
 * ".<dest>.previous.omniterm-part-<uniqueId>", never over [MAX_ENTRY_NAME_BYTES] bytes.
 *
 * The ".previous" marker and the staging suffix are reserved FIRST (the destination is
 * truncated to what remains), because building this name as
 * `stagedSiblingName("$dest.previous")` truncated from the tail: for a destination over
 * ~194 bytes the truncation ate the ".previous" marker itself, the backup became
 * indistinguishable from an ordinary staging file, and the janitor swept the only copy
 * of the user's file after a process death between the two renames. With the marker
 * reserved it always survives intact; only the embedded destination may be shortened
 * (for destinations over the reserved budget), and [commitBackupDestName] then recovers
 * exactly the name embedded here, deterministically.
 */
internal fun commitBackupSiblingName(destName: String, uniqueId: String = java.util.UUID.randomUUID().toString()): String {
    val suffix = "$STAGED_FILE_MARKER$uniqueId"
    val budget = MAX_ENTRY_NAME_BYTES - 1 -
        COMMIT_BACKUP_PREVIOUS.toByteArray(Charsets.UTF_8).size -
        suffix.toByteArray(Charsets.UTF_8).size
    return ".${truncateNameToByteBudget(destName, budget)}$COMMIT_BACKUP_PREVIOUS$suffix"
}

/** True for a commit-backup sibling name (either shape above); such files are never swept. */
internal fun isCommitBackupName(name: String): Boolean =
    name.endsWith(COMMIT_BACKUP_PREVIOUS) && STAGED_FILE_MARKER in name ||
        "$COMMIT_BACKUP_PREVIOUS$STAGED_FILE_MARKER" in name

/**
 * The destination name a commit backup belongs to, or null when [name] is not a backup for any
 * file. Recognises both backup shapes above.
 */
internal fun commitBackupDestName(name: String): String? {
    if (!name.startsWith(".")) return null
    val previousMarker = "$COMMIT_BACKUP_PREVIOUS$STAGED_FILE_MARKER"
    val previousIndex = name.indexOf(previousMarker)
    if (previousIndex > 1) return name.substring(1, previousIndex)
    if (name.endsWith(COMMIT_BACKUP_PREVIOUS)) {
        val markerIndex = name.indexOf(STAGED_FILE_MARKER)
        if (markerIndex > 1) return name.substring(1, markerIndex)
    }
    return null
}

/** True when [name] is the commit backup of the file named [destName]. */
internal fun isCommitBackupFor(name: String, destName: String): Boolean =
    commitBackupDestName(name) == destName

/**
 * How many UTF-8 bytes of a destination a standard commit-backup name embeds: the 255-byte
 * entry budget minus the leading dot, the ".previous" marker and the staging suffix carrying a
 * 36-char UUID. A destination longer than this is embedded truncated at a character boundary.
 */
internal const val COMMIT_BACKUP_EMBEDDED_BUDGET_BYTES =
    MAX_ENTRY_NAME_BYTES - 1 - 9 - (15 + 36) // ".previous", ".omniterm-part-", 36-char UUID

/**
 * True when [embedded] (the destination name a backup embeds) is long enough that truncation at
 * construction may have shortened it: at most one 4-byte character short of the budget — so a
 * 198-byte CJK destination (embedded 192 bytes, budget 194) and a 255-byte one both count,
 * while every shorter destination is embedded whole and recovered exactly.
 */
internal fun embeddedDestMayBeTruncated(embedded: String): Boolean =
    embedded.toByteArray(Charsets.UTF_8).size > COMMIT_BACKUP_EMBEDDED_BUDGET_BYTES - 4

/** What a listing should do with one commit backup, given the names present beside it. */
internal enum class CommitBackupDispositionKind {
    /**
     * Its destination stands under the EXACT embedded name: the only orphan-deletable kind.
     * (A longer name merely sharing the embedded prefix may be an unrelated neighbour, so
     * prefix matches are never swept — see [PREFIX_PRESENT_LEFT].)
     */
    DEST_PRESENT,

    /**
     * Its destination is missing, no present name has the embedded name as a strict prefix,
     * and the embedded name is provably whole (shorter than the embedding budget): rename
     * the backup back to it, resurfacing the file under its visible name.
     */
    RESTORE_TO_EMBEDDED,

    /**
     * One present longer name starts with the embedded name: the destination may stand under
     * that name, but it may equally be an unrelated neighbour — leave the backup listed and
     * untouched (never swept, never renamed to the embedded/truncated name).
     */
    PREFIX_PRESENT_LEFT,

    /** Several present names start with the embedded name: ambiguous, leave it listed. */
    AMBIGUOUS_PREFIX,

    /**
     * No present match, but the embedded name fills the whole budget (a truncated max-length
     * name is indistinguishable from a whole max-length one): leave it listed, never guess.
     */
    TRUNCATED_WITHOUT_MATCH,
}

/** [kind] plus, where one is known, the full destination name it was decided against. */
internal data class CommitBackupDisposition(val kind: CommitBackupDispositionKind, val destName: String?)

/**
 * Decides [backupName]'s fate against [presentNames] (the folder's other entry names), in
 * never-guess order:
 * 1. The embedded name itself stands beside it: destination present — the ONLY case the
 *    orphan sweep may delete (a longer prefixed neighbour proves nothing: it may be an
 *    unrelated file that merely shares the prefix, and sweeping on it deleted the only
 *    copy after 60 s).
 * 2. Any present name has the embedded name as a strict prefix: the destination may stand
 *    under it (one candidate) or several may compete (ambiguous) — either way the backup
 *    is left listed and untouched, never renamed to the embedded/truncated name.
 * 3. No prefix present and the embedded name is shorter than the embedding budget: it is
 *    provably whole (truncation only ever fills the budget), so restore it to that name —
 *    this covers whole 191–193-byte names that an earlier band misclassified as truncated.
 * 4. No prefix present but the embedded name fills the budget: whole-max-length and
 *    truncated are indistinguishable — left listed, never guessed.
 * The long-name trap this closes: prefix-matching a backup to its destination used to
 * recover the TRUNCATED embedded name — renaming the only copy of a 198-byte file to a
 * wrong visible name even though the real destination stood beside it.
 */
internal fun commitBackupDisposition(backupName: String, presentNames: Collection<String>): CommitBackupDisposition? {
    val embedded = commitBackupDestName(backupName) ?: return null
    val present = presentNames.filter { it != backupName }
    if (embedded in present) {
        return CommitBackupDisposition(CommitBackupDispositionKind.DEST_PRESENT, embedded)
    }
    val prefixMatches = present.filter { it != embedded && it.startsWith(embedded) }
    if (prefixMatches.isNotEmpty()) {
        return if (prefixMatches.size == 1) {
            CommitBackupDisposition(CommitBackupDispositionKind.PREFIX_PRESENT_LEFT, prefixMatches.single())
        } else {
            CommitBackupDisposition(CommitBackupDispositionKind.AMBIGUOUS_PREFIX, null)
        }
    }
    val embeddedBytes = embedded.toByteArray(Charsets.UTF_8).size
    return if (embeddedBytes < COMMIT_BACKUP_EMBEDDED_BUDGET_BYTES) {
        CommitBackupDisposition(CommitBackupDispositionKind.RESTORE_TO_EMBEDDED, embedded)
    } else {
        CommitBackupDisposition(CommitBackupDispositionKind.TRUNCATED_WITHOUT_MATCH, null)
    }
}

/**
 * True when [name] may be the commit backup OF [destName]: the embedded name is [destName]
 * itself, or [destName] is the longer name a truncated embedded prefix belongs to. Callers that
 * act (restore) must still require a single candidate — several prefix matches stay ambiguous.
 */
internal fun commitBackupMayBeFor(name: String, destName: String): Boolean {
    val embedded = commitBackupDestName(name) ?: return false
    return embedded == destName || (embeddedDestMayBeTruncated(embedded) && destName.startsWith(embedded))
}

// ── In-app text editor: one size limit and byte-accurate open guards for both browsers ────────

/** The most bytes either file editor will open. Enforced on bytes actually read, never on a listing size. */
internal const val TEXT_EDITOR_MAX_BYTES: Long = 5L * 1024 * 1024

/** How many leading bytes are scanned for a NUL when deciding a file is binary, not text. */
internal const val EDITOR_BINARY_SCAN_BYTES = 8 * 1024

/**
 * Decode [bytes] as UTF-8 strictly: malformed input (a Latin-1 byte past the NUL scan window, a
 * UTF-16BE BOM, an overlong form) throws instead of being silently replaced with U+FFFD the way
 * `String(bytes, UTF_8)` does — that lossy decode is what let binary content open in the editor
 * and then be written back corrupted on save. The refusal message matches [editorOpenRefusal]'s
 * binary wording, so either guard reads the same on screen.
 */
internal fun decodeUtf8Strict(bytes: ByteArray): String {
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        throw IOException(
            "This looks like a binary file, not text — it is not valid UTF-8, so refusing to open it in the editor.",
            e,
        )
    }
}

/**
 * Strict base64 decode of [encoded] (whitespace ignored, as line-wrapped encoder output has
 * it), or null when the text is not canonical padded base64. This is the byte-exact leg of the
 * sudo editor read: the host base64-encodes the file so the exec channel's lossy String decode
 * can never mangle bytes before [decodeUtf8Strict] judges them — a Latin-1 or binary file then
 * refuses at open instead of opening as replacement characters and being written back corrupted.
 * Hand-rolled because `java.util.Base64` needs API 26 and the app supports 24.
 */
internal fun decodeBase64Strict(encoded: String): ByteArray? {
    val clean = encoded.filterNot { it == '\n' || it == '\r' || it == '\t' || it == ' ' }
    if (clean.isEmpty()) return ByteArray(0)
    if (clean.length % 4 != 0) return null
    val padding = clean.takeLastWhile { it == '=' }.length
    if (padding > 2) return null
    fun valueOf(c: Char): Int = when (c) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }
    val out = ByteArray(clean.length / 4 * 3)
    var outIndex = 0
    var index = 0
    while (index < clean.length) {
        val lastGroup = index + 4 == clean.length
        val a = valueOf(clean[index])
        val b = valueOf(clean[index + 1])
        val cPadding = lastGroup && padding == 2
        val dPadding = lastGroup && padding >= 1
        val c = if (cPadding) 0 else valueOf(clean[index + 2])
        val d = if (dPadding) 0 else valueOf(clean[index + 3])
        if (a < 0 || b < 0 || c < 0 || d < 0) return null
        if (!lastGroup && (clean[index + 2] == '=' || clean[index + 3] == '=')) return null
        out[outIndex++] = ((a shl 2) or (b shr 4)).toByte()
        if (!cPadding) out[outIndex++] = (((b and 15) shl 4) or (c shr 2)).toByte()
        if (!dPadding) out[outIndex++] = (((c and 3) shl 6) or d).toByte()
        index += 4
    }
    return out.copyOf(outIndex)
}

/** Markers framing a sudo editor save's base64 read-back of the installed file (see the VM's save). */
internal const val SUDO_SAVE_B64_BEGIN = "__OT_SAVED_B64__"
internal const val SUDO_SAVE_B64_END = "__OT_SAVED_B64_END__"

/**
 * The bytes a sudo save read back between [SUDO_SAVE_B64_BEGIN]/[SUDO_SAVE_B64_END], or null
 * when the framing or the base64 is missing/unreadable (no base64 tool on the host, the install
 * refused before the read-back, a truncated capture). Null means UNCONFIRMED to the caller —
 * never a match: a save is only confirmed by byte-comparing what came back.
 */
internal fun sudoSaveReadbackBytes(output: String): ByteArray? {
    val lines = output.lineSequence().map { it.trim() }.toList()
    val begin = lines.indexOf(SUDO_SAVE_B64_BEGIN)
    if (begin < 0) return null
    val end = lines.indexOf(SUDO_SAVE_B64_END)
    if (end <= begin) return null
    val encoded = lines.subList(begin + 1, end).joinToString("") { it.filterNot(Char::isWhitespace) }
    return decodeBase64Strict(encoded)
}

/**
 * Whether a sudo editor save is confirmed: true when the base64 read-back byte-matches
 * [expectedBytes]; false when it reads back different; null when unconfirmed (the caller
 * keeps the editor open). When there is NO read-back because the host has no base64 tool —
 * the framing markers are absent, not merely unparsable — and the `wc -c` size matches, the
 * save confirms on that (weaker) size evidence instead of looping forever on "try saving
 * again": the caller labels it as size-checked. A present-but-unreadable read-back stays
 * unconfirmed even when the size matches.
 */
internal fun sudoSaveConfirmed(
    readBack: ByteArray?,
    wcSize: Long,
    expectedBytes: ByteArray,
    readbackMarkersPresent: Boolean,
): Boolean? = when {
    readBack != null -> readBack.contentEquals(expectedBytes)
    !readbackMarkersPresent && wcSize == expectedBytes.size.toLong() -> true
    else -> null
}

/**
 * Why [bytes] must not be opened in the text editor, or null when they may: too many bytes for
 * the editor limit, a NUL byte in the first chunk, or bytes that are not valid UTF-8 at all
 * (binary content a lossy decode would corrupt on save; the NUL scan alone misses e.g. a Latin-1
 * or UTF-16 file whose first NUL sits past the scan window). The decision is on the bytes actually
 * read.
 */
internal fun editorOpenRefusal(bytes: ByteArray, limit: Long = TEXT_EDITOR_MAX_BYTES): String? {
    if (bytes.size.toLong() > limit) {
        return "File is too large to edit in-app (${bytes.size} bytes; limit $limit bytes)."
    }
    val scanLength = minOf(bytes.size, EDITOR_BINARY_SCAN_BYTES)
    for (index in 0 until scanLength) {
        if (bytes[index] == 0.toByte()) {
            return "This looks like a binary file, not text — refusing to open it in the editor."
        }
    }
    return try {
        decodeUtf8Strict(bytes)
        null
    } catch (e: IOException) {
        e.message
    }
}

/** [editorOpenRefusal] for text already decoded by a read path (the check is on its UTF-8 bytes). */
internal fun textEditorOpenRefusal(text: String, limit: Long = TEXT_EDITOR_MAX_BYTES): String? =
    editorOpenRefusal(text.toByteArray(Charsets.UTF_8), limit)

/**
 * A sink wrapper that aborts its writer the moment more than [limit] bytes arrive, so a download
 * stops instead of buffering (or writing) a whole oversized file first. [tooLargeMessage] is the
 * honest error for that surface — the editor's wording for the editor's sink, the preview's and
 * open-with's for theirs — so a cap never reports another feature's limit.
 */
internal class CappedOutputStream(
    private val delegate: OutputStream,
    private val limit: Long,
    private val tooLargeMessage: String,
) : OutputStream() {
    var size: Long = 0L
        private set

    private fun account(extra: Int) {
        size += extra
        if (size > limit) {
            throw IOException(tooLargeMessage)
        }
    }

    override fun write(b: Int) {
        account(1)
        delegate.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        account(len)
        delegate.write(b, off, len)
    }

    override fun flush() = delegate.flush()

    override fun close() = delegate.close()
}

/**
 * An in-memory [CappedOutputStream]: aborts its writer past [limit] instead of buffering a whole
 * oversized file first. The default refusal message matches [editorOpenRefusal]'s too-large
 * wording; other surfaces pass their own.
 */
internal class CappedByteArrayOutputStream(
    limit: Long,
    tooLargeMessage: String = "File is too large to edit in-app (over $limit bytes).",
) : OutputStream() {
    private val delegate = java.io.ByteArrayOutputStream()
    private val capped = CappedOutputStream(delegate, limit, tooLargeMessage)

    val size: Long get() = capped.size

    override fun write(b: Int) = capped.write(b)

    override fun write(b: ByteArray, off: Int, len: Int) = capped.write(b, off, len)

    override fun flush() = capped.flush()

    override fun close() = capped.close()

    fun toByteArray(): ByteArray = delegate.toByteArray()
}

/**
 * Download [path] for the text editor, refusing (throwing) anything [editorOpenRefusal] rejects.
 * Bytes are counted as they stream in and the download aborts past [limit]; a client that ignores
 * the abort is still caught by the post-download check on the bytes actually received.
 */
internal suspend fun RemoteFsClient.downloadTextForEditor(path: String, limit: Long = TEXT_EDITOR_MAX_BYTES): ByteArray {
    val capped = CappedByteArrayOutputStream(limit)
    downloadTo(path, capped)
    val bytes = capped.toByteArray()
    editorOpenRefusal(bytes, limit)?.let { throw java.io.IOException(it) }
    return bytes
}

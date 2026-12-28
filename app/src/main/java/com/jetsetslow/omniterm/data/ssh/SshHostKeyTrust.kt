package com.jetsetslow.omniterm.data.ssh

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import com.jetsetslow.omniterm.data.KnownHost
import com.jetsetslow.omniterm.data.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

data class HostKeyApprovalRequest(
    val host: String,
    val keyType: String,
    val fingerprint: String,
    val deferred: CompletableDeferred<Boolean>,
) {
    /** Where the question is; its time limit starts again with each phase but [HostKeyQuestionPhase.WAITING]. */
    internal val phase = MutableStateFlow(HostKeyQuestionPhase.ASKED)
}

internal enum class HostKeyQuestionPhase {
    /** Handed to the UI, which has not taken it yet. The limit runs, in case it never does. */
    ASKED,

    /** Behind another question, where nobody can see it. The limit is on hold. */
    WAITING,

    /** On screen. The limit runs. */
    SHOWN,
}

/**
 * Runs [connect], a blocking SSH connect, for the calling coroutine: cancelling that coroutine
 * refuses and withdraws a host-key question [connect] is waiting on, instead of leaving it on
 * screen for a connection nobody wants any more.
 */
internal suspend fun <T> askingHostKeysAsCaller(connect: () -> T): T =
    SshHostKeyTrust.askingFor(currentCoroutineContext(), connect)

/** [Session.connect] through [askingHostKeysAsCaller]. */
internal suspend fun Session.connectAsCaller(timeoutMs: Int) = askingHostKeysAsCaller { connect(timeoutMs) }

internal object SshHostKeyTrust {
    private const val PREFS = "ssh_host_key_trust"
    private const val APPROVAL_TIMEOUT_MS = 120_000L

    @Volatile private var prefs: SharedPreferences? = null

    /**
     * The active AppViewModel's first-connect approval handler. Registration is owner-token based:
     * a retiring ViewModel may clear only its own handler, never a newer instance's handler.
     */
    private data class ApprovalRegistration(
        val owner: Any,
        val handler: (HostKeyApprovalRequest) -> Unit,
    )

    @Volatile private var approvalRegistration: ApprovalRegistration? = null
    private val firstPinCommitLock = Any()

    /** The coroutine a connect on this thread runs for. JSch asks about host keys on that thread. */
    private val connectingFor = ThreadLocal<CoroutineContext?>()

    internal fun <T> askingFor(caller: CoroutineContext?, connect: () -> T): T {
        val outer = connectingFor.get()
        connectingFor.set(caller)
        try {
            return connect()
        } finally {
            connectingFor.set(outer)
        }
    }

    /**
     * Keys the user rejected during this run, as "host|type|fingerprint". Every background check
     * of such a host used to ask about the same key again, every few seconds. Now those checks fail
     * closed quietly, and a connection the user starts asks again (see [allowPromptAgain]). Kept in
     * memory only, so a restart asks again too.
     */
    private val rejectedKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun rejectionKey(request: HostKeyApprovalRequest) =
        "${request.host}|${request.keyType}|${request.fingerprint}"

    /** The user rejected [request]'s key: don't ask about it again until they connect themselves. */
    fun rememberRejection(request: HostKeyApprovalRequest) {
        rejectedKeys.add(rejectionKey(request))
    }

    /** The user is connecting to this host themselves, so a key they rejected may be asked about again. */
    fun allowPromptAgain(host: String, port: Int) {
        val aliases = storageAliases(host, port)
        rejectedKeys.removeIf { key -> aliases.any { alias -> key.startsWith("$alias|") } }
    }

    /**
     * Asks [handler] whether to trust a host's first key, unless the user already rejected this
     * exact key during this run. With no handler (a background worker, early start-up) it fails
     * closed: an unknown host must be trusted interactively before unattended use.
     */
    internal fun approveFirstKey(
        handler: ((HostKeyApprovalRequest) -> Unit)?,
        request: HostKeyApprovalRequest,
        timeoutMs: Long = APPROVAL_TIMEOUT_MS,
    ): Boolean {
        val user = connectingFor.get()?.get(WaitingForUser)
        val approved = when {
            handler == null || rejectionKey(request) in rejectedKeys -> {
                request.deferred.complete(false)
                false
            }
            user == null -> awaitApproval(handler, request, timeoutMs)
            else -> user.during { awaitApproval(handler, request, timeoutMs) }
        }
        user?.hostKeyNotConfirmed = !approved
        return approved
    }

    private fun sha256Fingerprint(encodedKey: String): String = runCatching {
        val bytes = Base64.decode(encodedKey, Base64.NO_WRAP)
        val md = java.security.MessageDigest.getInstance("SHA-256")
        Base64.encodeToString(md.digest(bytes), Base64.NO_WRAP)
            .trimEnd('=').let { "SHA256:$it" }
    }.getOrDefault("(unknown)")

    @Synchronized
    fun registerApprovalHandler(owner: Any, handler: (HostKeyApprovalRequest) -> Unit) {
        approvalRegistration = ApprovalRegistration(owner, handler)
    }

    @Synchronized
    fun clearApprovalHandler(owner: Any) {
        if (approvalRegistration?.owner === owner) approvalRegistration = null
    }

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun repository(): HostKeyRepository = TofuHostKeyRepository(
        prefs ?: error("SshHostKeyTrust.init must be called before opening SSH sessions"),
    )

    fun listKnownHosts(): List<KnownHost> {
        val p = prefs ?: return emptyList()
        return p.all.mapNotNull { (storageKey, rawValue) ->
            val decoded = readStoredStatic(rawValue as? String) ?: return@mapNotNull null
            val parts = storageKey.split("|", limit = 2)
            val host = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val keyType = parts.getOrNull(1) ?: ""
            KnownHost(host, keyType, sha256Fingerprint(decoded))
        }
    }

    private fun readStoredStatic(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return if (SecretStore.isEncrypted(raw)) SecretStore.decrypt(raw) else raw
    }

    /** All pinned host keys as storage key ("host|type") → base64 public key, decrypted —
     *  used by the app backup so a restored fleet keeps its trust store. */
    fun exportEntries(): Map<String, String> {
        val p = prefs ?: return emptyMap()
        return p.all.entries.mapNotNull { (key, value) ->
            readStoredStatic(value as? String)?.let { key to it }
        }.toMap()
    }

    /** Import pinned host keys from a backup (encrypting at rest). Existing pins always win —
     *  a backup must never silently replace a key this device has already verified, nor add one of
     *  another type to a host it already trusts: the server could then answer with that key. */
    fun importEntries(entries: Map<String, String>) {
        val p = prefs ?: return
        val pinnedHosts = p.all.keys.mapTo(mutableSetOf()) { it.substringBefore('|') }
        val edit = p.edit()
        var changed = false
        for ((key, encoded) in entries) {
            if (!key.contains('|') || encoded.isBlank() || key.substringBefore('|') in pinnedHosts) continue
            edit.putString(key, SecretStore.encrypt(encoded) ?: encoded)
            changed = true
        }
        if (changed) edit.apply()
    }

    /** Replace the complete trust snapshot, used only to compensate a failed transactional restore. */
    fun replaceEntries(entries: Map<String, String>) {
        val p = prefs ?: return
        val edit = p.edit().clear()
        entries.forEach { (key, encoded) ->
            if (key.contains('|') && encoded.isNotBlank()) {
                edit.putString(key, SecretStore.encrypt(encoded) ?: encoded)
            }
        }
        check(edit.commit()) { "Could not restore SSH host-key snapshot" }
    }

    /**
     * Every storage-key alias prefix a given host/port can be pinned under. Matches the aliasing
     * used by [hasPinnedKey] and [removeHost] so callers don't re-derive the convention.
     */
    private fun storageAliases(host: String, port: Int): Set<String> =
        setOf(host, "$host:$port", "[$host]:$port")

    /**
     * Filter a backup's exported trust entries ("<alias>|<type>" → key) down to those whose host
     * belongs to one of [hosts] (host to port). Used at restore time so pinned keys are imported
     * only for servers actually restored — orphaned trust entries for skipped/limited hosts are
     * dropped. Returns the kept entries; the count of dropped entries is `entries.size - result.size`.
     */
    fun filterEntriesForHosts(entries: Map<String, String>, hosts: Collection<Pair<String, Int>>): Map<String, String> {
        if (entries.isEmpty()) return entries
        val aliases = hosts.flatMap { (host, port) -> storageAliases(host, port) }.toSet()
        return entries.filter { (key, _) ->
            aliases.any { alias -> key.startsWith("$alias|") }
        }
    }

    /** True when at least one host key (any type) is already pinned for this host. */
    fun hasPinnedKey(host: String, port: Int): Boolean {
        val trustedPrefs = prefs ?: return false
        val aliases = storageAliases(host, port)
        return trustedPrefs.all.keys.any { key -> aliases.any { alias -> key.startsWith("$alias|") } }
    }

    /** Whether [request] asks about the host at this address. */
    fun asksAbout(request: HostKeyApprovalRequest, host: String, port: Int): Boolean =
        request.host in storageAliases(host, port)

    fun removeHost(host: String, port: Int) {
        val trustedPrefs = prefs ?: return
        val edit = trustedPrefs.edit()
        val aliases = storageAliases(host, port)
        trustedPrefs.all.keys
            .filter { key -> aliases.any { alias -> key.startsWith("$alias|") } }
            .forEach(edit::remove)
        edit.apply()
    }

    private class TofuHostKeyRepository(
        private val prefs: SharedPreferences,
    ) : HostKeyRepository {
        override fun check(host: String?, key: ByteArray?): Int {
            val normalizedHost = host?.takeIf { it.isNotBlank() } ?: return HostKeyRepository.NOT_INCLUDED
            val publicKey = key ?: return HostKeyRepository.NOT_INCLUDED
            val hostKey = runCatching { HostKey(normalizedHost, publicKey) }.getOrNull()
                ?: return HostKeyRepository.NOT_INCLUDED
            val storageKey = storageKey(normalizedHost, hostKey.getType())
            val encoded = encode(publicKey)
            val rawStored = prefs.getString(storageKey, null)
            val trusted = readStored(rawStored)
            return when {
                // A trusted host answering with a key of another type is a changed key, not a new
                // host. JSch asks for the types trusted here first (prefer_known_host_key_types), so
                // a server that still has its trusted key keeps using it.
                trusted == null && matchingEntries(normalizedHost, null).isNotEmpty() -> HostKeyRepository.CHANGED
                trusted == null -> {
                    val approved = approveFirstKey(
                        approvalRegistration?.handler,
                        HostKeyApprovalRequest(normalizedHost, hostKey.getType(), sha256Fingerprint(encoded), CompletableDeferred()),
                    )
                    if (!approved) return HostKeyRepository.NOT_INCLUDED
                    persistApprovedFirstPin(
                        encoded = encoded,
                        readCurrent = { readStored(prefs.getString(storageKey, null)) },
                        write = { value ->
                            val toStore = SecretStore.encrypt(value) ?: value
                            prefs.edit().putString(storageKey, toStore).commit()
                        },
                    )
                }
                trusted == encoded -> {
                    // Key matches — migrate legacy plaintext entry to encrypted in-place
                    if (!SecretStore.isEncrypted(rawStored)) {
                        val toStore = SecretStore.encrypt(encoded) ?: encoded
                        prefs.edit().putString(storageKey, toStore).apply()
                    }
                    HostKeyRepository.OK
                }
                else -> HostKeyRepository.CHANGED
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {
            if (hostkey == null) return
            val encoded = hostkey.getKey()
            val toStore = SecretStore.encrypt(encoded) ?: encoded
            prefs.edit()
                .putString(storageKey(hostkey.getHost(), hostkey.getType()), toStore)
                .apply()
        }

        override fun remove(host: String?, type: String?) {
            if (host.isNullOrBlank()) return
            val edit = prefs.edit()
            matchingEntries(host, type).forEach { edit.remove(it.first) }
            edit.apply()
        }

        override fun remove(host: String?, type: String?, key: ByteArray?) {
            if (host.isNullOrBlank()) return
            val encodedKey = key?.let(::encode)
            val edit = prefs.edit()
            matchingEntries(host, type)
                .filter { encodedKey == null || it.second == encodedKey }
                .forEach { edit.remove(it.first) }
            edit.apply()
        }

        override fun getKnownHostsRepositoryID(): String = PREFS

        override fun getHostKey(): Array<HostKey> =
            prefs.all.mapNotNull { (key, value) -> toHostKey(key, readStored(value as? String)) }.toTypedArray()

        override fun getHostKey(host: String?, type: String?): Array<HostKey> =
            matchingEntries(host, type).mapNotNull { toHostKey(it.first, it.second) }.toTypedArray()

        private fun matchingEntries(host: String?, type: String?): List<Pair<String, String>> {
            val prefix = host?.takeIf { it.isNotBlank() }?.let { "${it}|" }
            return prefs.all.mapNotNull { (key, value) ->
                val decoded = readStored(value as? String) ?: return@mapNotNull null
                val parts = key.split("|", limit = 2)
                val entryHost = parts.getOrNull(0)
                val entryType = parts.getOrNull(1)
                val hostMatches = prefix == null || key.startsWith(prefix)
                val typeMatches = type.isNullOrBlank() || entryType == type
                if (entryHost != null && hostMatches && typeMatches) key to decoded else null
            }
        }

        private fun toHostKey(storageKey: String, encodedKey: String?): HostKey? {
            if (encodedKey.isNullOrBlank()) return null
            val parts = storageKey.split("|", limit = 2)
            val host = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
            return runCatching { HostKey(host, Base64.decode(encodedKey, Base64.NO_WRAP)) }.getOrNull()
        }

        // Reads a stored value: decrypt if encrypted, return as-is if legacy plaintext, null if blank.
        private fun readStored(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return if (SecretStore.isEncrypted(raw)) SecretStore.decrypt(raw) else raw
        }

        private fun storageKey(host: String, type: String): String = "$host|$type"
        private fun encode(key: ByteArray): String = Base64.encodeToString(key, Base64.NO_WRAP)
    }

    /**
     * JSch calls HostKeyRepository synchronously, so bridge the UI decision with a strict deadline,
     * which does not count time spent behind another question ([HostKeyQuestionPhase.WAITING]).
     * Completing an unanswered request as rejected also makes any late UI action a harmless no-op.
     * Cancelling the coroutine this connect runs for ([askingHostKeysAsCaller]) rejects it at once.
     */
    internal fun awaitApproval(
        handler: (HostKeyApprovalRequest) -> Unit,
        request: HostKeyApprovalRequest,
        timeoutMs: Long = APPROVAL_TIMEOUT_MS,
    ): Boolean {
        if (timeoutMs <= 0L) {
            request.deferred.complete(false)
            return false
        }
        val caller = connectingFor.get()?.get(Job)
        return try {
            caller?.ensureActive()
            handler(request)
            runBlocking(caller ?: EmptyCoroutineContext) {
                val limit = launch {
                    request.phase.collectLatest { phase ->
                        if (phase != HostKeyQuestionPhase.WAITING) {
                            delay(timeoutMs)
                            request.deferred.complete(false)
                        }
                    }
                }
                try {
                    request.deferred.await()
                } finally {
                    limit.cancel()
                }
            }
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            false
        } finally {
            // Fail closed on timeout, handler failure, cancellation, or thread interruption.
            request.deferred.complete(false)
        }
    }

    /**
     * Persist a TOFU approval without allowing two concurrent first connections to replace each
     * other's key. Both may have observed an empty preference before showing their dialogs, so the
     * pin must be re-read under one process-wide commit lock after approval. The first approved key
     * wins; an identical concurrent key is accepted, while a different key is reported as changed.
     */
    internal fun persistApprovedFirstPin(
        encoded: String,
        readCurrent: () -> String?,
        write: (String) -> Boolean,
    ): Int = synchronized(firstPinCommitLock) {
        when (readCurrent()) {
            null -> if (write(encoded)) HostKeyRepository.OK else HostKeyRepository.NOT_INCLUDED
            encoded -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }
}

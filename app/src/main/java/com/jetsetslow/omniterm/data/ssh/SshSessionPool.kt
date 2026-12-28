package com.jetsetslow.omniterm.data.ssh

import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Caches one connected JSch [Session] per (host, port, user, credential) key so repeated one-shot
 * commands reuse a single authenticated connection — and open lightweight per-command exec
 * channels on it — instead of re-running the full SSH handshake on every call.
 *
 * Why this matters: the telemetry poller fans out to every host on a 15s timer, and the Monitor
 * tabs add their own loops. Without pooling, each cycle re-authenticated to every host (expensive
 * RSA/ed25519 auth, battery drain, and a fast way to trip `MaxStartups`/fail2ban). With pooling we
 * authenticate once per host and keep the session warm with SSH keepalives.
 *
 * A session that has dropped is detected via [Session.isConnected] and transparently rebuilt.
 * Interactive shells are deliberately NOT pooled — they own their own session lifecycle (see
 * JschTerminalSession), and tearing a shell down must not kill a session shared with exec calls.
 */
internal class SshSessionPool(
    private val connectTimeoutMs: Int,
    private val idleTtlMs: Long = SESSION_POOL_IDLE_TTL_MS,
) {
    /** [signedInByUser]: the user answered the host's sign-in questions, which no later connection can repeat. */
    private class Entry(val session: Session, val generation: Long, val signedInByUser: Boolean = false) {
        val leases = AtomicInteger(0)
        val retired = AtomicBoolean(false)
        /** When this session was last leased (or released); the idle sweep expires from here. */
        @Volatile var lastUsedMs: Long = System.currentTimeMillis()
    }

    /** One per-key connect mutex plus its live reference count, so idle keys' locks can go. */
    private class LockEntry {
        val mutex = Mutex()
        val refs = AtomicInteger(0)
    }

    /**
     * [reused]: the session was connected before this lease, so its network may have gone away
     * since without JSch noticing; a new one has just signed in.
     */
    internal class Lease internal constructor(
        val session: Session,
        val reused: Boolean = false,
        private val releaseAction: () -> Unit,
    ) : AutoCloseable {
        private val released = AtomicBoolean(false)
        override fun close() {
            if (released.compareAndSet(false, true)) releaseAction()
        }
    }

    private val sessions = ConcurrentHashMap<String, Entry>()
    private val locks = ConcurrentHashMap<String, LockEntry>()
    private val lifecycleGeneration = AtomicLong(0)

    /** When the idle sweep last ran; it is throttled (see [sweepIdle]), not run per acquire. */
    private val lastSweepMs = AtomicLong(0L)

    /**
     * Until when each key's host is known to ask a question only the user can answer. Background
     * work fails fast until then instead of reconnecting every poll: each unanswered attempt is a
     * failed sign-in in the host's log, and enough of them trip fail2ban.
     */
    private val needsUserUntil = ConcurrentHashMap<String, Long>()

    /** What each of [needsUserUntil]'s hosts wants: a question answered, or a security key touched. */
    private val needsUserBecause = ConcurrentHashMap<String, String>()

    /** Which pooled session [c] may share: one per route too, so a host never reuses another route's. */
    internal fun key(c: SshCredentials): String =
        "${c.username}@${c.host}:${c.port}" +
            "|pw=${fingerprint(c.password)}|pk=${fingerprint(c.privateKeyPem)}|pp=${fingerprint(c.passphrase)}" +
            "|cert=${fingerprint(c.certificate)}" +
            "|proxy=${c.proxyType}:${c.proxyUser}@${c.proxyHost}:${c.proxyPort}:${fingerprint(c.proxyPassword)}" +
            ":${fingerprint(c.proxyKeyPem)}:${fingerprint(c.proxyCertificate)}|ka=${c.keepAliveSeconds}|z=${c.compression}" +
            "|tun=${c.tunnelId}:${c.tunnelHost}|jump=${c.jumpTunnelHost}"

    private fun fingerprint(secret: String?): String {
        if (secret.isNullOrEmpty()) return "empty"
        val digest = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /**
     * Return a connected session for [creds], reusing a live cached one or building a new one.
     * A new one asks [interactiveAuth] the host's sign-in questions; null for background work.
     */
    suspend fun acquire(creds: SshCredentials, interactiveAuth: InteractiveAuth? = null): Lease {
        sweepIdle()
        val k = key(creds)
        var expectedGeneration = lifecycleGeneration.get()
        // Per-key lock so two concurrent callers for the same host don't both open a session.
        // The reference is counted under the locks monitor (increment here, decrement when the
        // caller leaves the mutex), so the map entry can be dropped once nobody holds or waits
        // on it and no session is cached for the key — otherwise it grew one entry per host
        // ever contacted, for the process's life.
        val lockEntry = synchronized(locks) {
            locks.getOrPut(k) { LockEntry() }.also { it.refs.incrementAndGet() }
        }
        try {
            return lockEntry.mutex.withLock {
            // Selection and the post-lease revalidation run in a loop so a validation failure
            // (the idle sweep or closeAll retired the just-selected entry between selection and
            // the lease increment) retries selection/build once under this mutex instead of
            // failing an unrelated browse with "pool was reset".
            var retriesLeft = 1
            while (true) {
            var reused = true
            val entry = sessions[k]?.takeIf {
                it.generation == expectedGeneration && !it.retired.get() && it.session.isConnected
            } ?: run {
                reused = false
                sessions.remove(k)?.let(::retire)
                if (interactiveAuth == null && (needsUserUntil[k] ?: 0L) > System.currentTimeMillis()) {
                    throw JSchException(needsUserBecause[k] ?: NEEDS_INTERACTIVE_AUTH)
                }
                val s = buildJschSession(creds, interactiveAuth?.askingForCaller())
                try {
                    s.connectAsCaller(connectTimeoutMs)
                    val signIn = s.userInfo as? KeyboardInteractiveUserInfo
                    val fresh = Entry(s, expectedGeneration, signedInByUser = signIn?.answeredByUser == true)
                    sessions[k] = fresh
                    needsUserUntil.remove(k)
                    fresh
                } catch (e: Throwable) {
                    runCatching { s.disconnect() }
                    currentCoroutineContext().ensureActive()
                    val message = signInFailureMessage(s, e)
                    if ((s.userInfo as? KeyboardInteractiveUserInfo)?.neededUser == true) {
                        needsUserUntil[k] = System.currentTimeMillis() + NEEDS_USER_RETRY_MS
                        needsUserBecause[k] = message
                    }
                    throw if (message == e.message) e else JSchException(message, e)
                }
            }
            // Take the lease before revalidating. If closeAll races just before this increment it
            // marks the entry retired and may disconnect it; the checks below reject it. If
            // closeAll races after the increment it sees an outstanding lease and defers the
            // disconnect until this caller finishes.
            entry.leases.incrementAndGet()
            entry.lastUsedMs = System.currentTimeMillis()
            if (entry.retired.get() || lifecycleGeneration.get() != expectedGeneration || !entry.session.isConnected) {
                sessions.remove(k, entry)
                retire(entry)
                release(entry)
                if (retriesLeft-- <= 0) error("SSH session pool was reset while acquiring a session")
                expectedGeneration = lifecycleGeneration.get()
                continue
            }
            return@withLock Lease(entry.session, reused) { release(entry) }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IllegalStateException("unreachable")
            }
        } finally {
            synchronized(locks) {
                if (lockEntry.refs.decrementAndGet() == 0 && !sessions.containsKey(k)) {
                    locks.remove(k, lockEntry)
                }
            }
        }
    }

    /**
     * Evicts sessions idle for over [idleTtlMs] with no lease outstanding (disconnecting them),
     * and drops per-key locks no caller references and no session backs. Runs from [acquire]
     * but throttled to at most once per [SESSION_POOL_SWEEP_MIN_INTERVAL_MS]: the telemetry
     * poller acquires constantly, and a full scan (sessions plus a filtering pass over the
     * lock map) on every one was quadratic-feeling churn for a sweep whose contents change
     * on a five-minute TTL. Eviction try-locks the entry's per-key mutex (the same one
     * acquires hold across selection and lease hand-out) and claims a lease inside it
     * (increment, then re-check), so it cannot interleave an acquire's hand-out. A busy
     * key is skipped for this sweep, not waited on: an acquire also holds that mutex
     * across a connect, and this sweep must not stall behind it. Expired needs-user
     * marks are swept here too, so those maps cannot grow one entry per painful host
     * forever. [nowMs] is a parameter so tests drive expiry deterministically.
     */
    internal fun sweepIdle(nowMs: Long = System.currentTimeMillis()) {
        val last = lastSweepMs.get()
        if (nowMs - last < SESSION_POOL_SWEEP_MIN_INTERVAL_MS) return
        if (!lastSweepMs.compareAndSet(last, nowMs)) return
        sessions.entries.forEach { (key, entry) ->
            val lockEntry = synchronized(locks) {
                locks.getOrPut(key) { LockEntry() }.also { it.refs.incrementAndGet() }
            }
            try {
                if (lockEntry.mutex.tryLock()) {
                    try {
                        if (sessions[key] === entry) {
                            entry.leases.incrementAndGet()
                            try {
                                if (entry.leases.get() == 1 && !entry.retired.get() &&
                                    sessionPoolIdleExpired(entry.lastUsedMs, nowMs, idleTtlMs) &&
                                    sessions.remove(key, entry)
                                ) {
                                    // leaseSignedIn and adopt take no per-key mutex. A lease that
                                    // landed after the check above keeps the entry: put it back
                                    // rather than retire it under its holder. A lease taken after
                                    // this re-check sees the removal (leaseSignedIn re-checks the
                                    // mapping) and backs out.
                                    if (entry.leases.get() == 1 || sessions.putIfAbsent(key, entry) != null) {
                                        retire(entry)
                                    }
                                }
                            } finally {
                                // The sweep's claim is not use: restamping lastUsedMs here would restart the
                                // idle clock on every sweep, so a session polled by constant acquires (each of
                                // which throttled-sweeps) would never reach the TTL. Only real leases touch.
                                release(entry, touch = false)
                            }
                        }
                    } finally {
                        lockEntry.mutex.unlock()
                    }
                }
            } finally {
                synchronized(locks) {
                    if (lockEntry.refs.decrementAndGet() == 0 && !sessions.containsKey(key)) {
                        locks.remove(key, lockEntry)
                    }
                }
            }
        }
        synchronized(locks) {
            val stale = locks.keys.filter { key ->
                locks[key]?.refs?.get() == 0 && !sessions.containsKey(key)
            }
            stale.forEach { locks.remove(it) }
        }
        needsUserUntil.entries.removeAll { nowMs >= it.value }
        needsUserBecause.keys.retainAll(needsUserUntil.keys)
    }

    /**
     * A lease on [creds]'s pooled session if the user signed it in (answered a one-time code) and it
     * is still connected, else null. A terminal opens on it rather than asking for another code.
     */
    fun leaseSignedIn(creds: SshCredentials): Lease? {
        val k = key(creds)
        val entry = sessions[k] ?: return null
        if (!entry.signedInByUser || entry.retired.get() || !entry.session.isConnected) return null
        entry.leases.incrementAndGet()
        // Re-checked after the increment, mapping included: an idle sweep that removed the entry
        // before it could see this lease retires it (see sweepIdle), so it must not be handed out.
        if (entry.retired.get() || sessions[k] !== entry || !entry.session.isConnected) {
            release(entry)
            return null
        }
        return Lease(entry.session) { release(entry) }
    }

    /**
     * Shares [session], which a terminal signed in to with the user's answers, with one-shot
     * commands for [creds]: the app's checks cannot answer such a question themselves. Returns the
     * terminal's lease, or null when a live session is already pooled and the terminal keeps its
     * own. The connection then lasts until it drops or is evicted, as any pooled one does.
     */
    fun adopt(creds: SshCredentials, session: Session): Lease? {
        val k = key(creds)
        val entry = Entry(session, lifecycleGeneration.get(), signedInByUser = true)
        entry.leases.incrementAndGet()
        while (true) {
            val current = sessions[k]
            if (current != null && !current.retired.get() && current.session.isConnected) return null
            val published = if (current == null) sessions.putIfAbsent(k, entry) == null else sessions.replace(k, current, entry)
            if (published) {
                current?.let(::retire)
                needsUserUntil.remove(k)
                return Lease(session) { release(entry) }
            }
        }
    }

    /**
     * Retire the cached session for [creds]. Existing channels retain a lease and may finish; the
     * underlying SSH connection is disconnected only after the final lease closes. Supplying
     * [suspect] prevents a late failure from evicting a newer replacement session.
     */
    fun evict(creds: SshCredentials, suspect: Session? = null) {
        val k = key(creds)
        if (suspect == null) needsUserUntil.remove(k)
        while (true) {
            val entry = sessions[k] ?: return
            if (suspect != null && entry.session !== suspect) return
            if (sessions.remove(k, entry)) {
                retire(entry)
                return
            }
        }
    }

    /** Disconnect and forget every pooled session. */
    fun closeAll() {
        val resetGeneration = lifecycleGeneration.incrementAndGet()
        // Never call clear(): an acquire that starts after the generation bump may legitimately
        // publish a post-reset entry while this method is scanning. Removing only entries from an
        // older generation guarantees every removed session is retired/disconnected. An acquire
        // that started before the bump but publishes late fails its generation recheck and retires
        // its own entry.
        sessions.entries.forEach { (key, entry) ->
            if (entryPredatesReset(entry.generation, resetGeneration) && sessions.remove(key, entry)) {
                retire(entry)
            }
        }
        // Do not clear per-key mutexes: a waiter may still hold a reference to one. Replacing it
        // here would allow a concurrent post-reset caller to use a second lock for the same key.
    }

    private fun release(entry: Entry, touch: Boolean = true) {
        if (touch) entry.lastUsedMs = System.currentTimeMillis()
        val remaining = entry.leases.decrementAndGet()
        check(remaining >= 0) { "SSH session lease released more than once" }
        if (remaining == 0 && entry.retired.get()) runCatching { entry.session.disconnect() }
    }

    private fun retire(entry: Entry) {
        entry.retired.set(true)
        if (entry.leases.get() == 0) runCatching { entry.session.disconnect() }
    }
}

/** How long background work leaves a host alone after it asked a question only the user can answer. */
private const val NEEDS_USER_RETRY_MS = 10 * 60_000L

/** How long a pooled session may sit without a lease before the acquire-time sweep evicts it. */
internal const val SESSION_POOL_IDLE_TTL_MS = 5 * 60_000L

/** The idle sweep runs at most this often however many acquires happen in between. */
internal const val SESSION_POOL_SWEEP_MIN_INTERVAL_MS = 30_000L

/** Whether a session last used at [lastUsedMs] has been idle past [idleTtlMs] at [nowMs]. */
internal fun sessionPoolIdleExpired(lastUsedMs: Long, nowMs: Long, idleTtlMs: Long): Boolean =
    nowMs - lastUsedMs >= idleTtlMs

internal fun entryPredatesReset(entryGeneration: Long, resetGeneration: Long): Boolean =
    entryGeneration < resetGeneration

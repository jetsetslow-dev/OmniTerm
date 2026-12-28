package com.jetsetslow.omniterm.data.ssh

import com.jcraft.jsch.Session
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The pool's idle sweep and expiry rule: sessions nobody leases any more are evicted (and
 * disconnected) once idle past the TTL, while a session with a lease outstanding is never
 * swept from under its holder.
 */
class SshSessionPoolTest {

    private fun creds(host: String) = SshCredentials(host = host, port = 22, username = "user", password = "pw")

    private fun connectedSession(): Session = mockk<Session>(relaxed = true).also {
        every { it.isConnected } returns true
    }

    @Test
    fun idleExpiryBoundary() {
        assertFalse(sessionPoolIdleExpired(lastUsedMs = 1_000, nowMs = 1_000 + SESSION_POOL_IDLE_TTL_MS - 1, SESSION_POOL_IDLE_TTL_MS))
        assertTrue(sessionPoolIdleExpired(lastUsedMs = 1_000, nowMs = 1_000 + SESSION_POOL_IDLE_TTL_MS, SESSION_POOL_IDLE_TTL_MS))
    }

    @Test
    fun sweepEvictsIdleUnleasedSessionsButNotLeasedOnes() {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        val idle = connectedSession()
        val held = connectedSession()
        val idleLease = pool.adopt(creds("idle.example"), idle)
        val heldLease = pool.adopt(creds("held.example"), held)
        check(idleLease != null && heldLease != null)
        idleLease.close()

        val farFuture = System.currentTimeMillis() + SESSION_POOL_IDLE_TTL_MS + 60_000
        pool.sweepIdle(nowMs = farFuture)

        verify(exactly = 1) { idle.disconnect() }
        verify(exactly = 0) { held.disconnect() }
        heldLease.close()
    }

    /**
     * N2 regression: the sweep's claim lease must not restamp lastUsedMs. With the restamp, a
     * sweep that finds a session not-yet-expired touches it, so the next sweep (30 s later, the
     * throttle) measures idle from that touch — under constant polling the TTL never fires.
     * The entry's lastUsedMs is aged by reflection; sweep one runs just before expiry, sweep
     * two (past the 30 s throttle) just after it, and must evict.
     */
    @Test
    fun sweepDoesNotRestampIdleSessionsItDidNotEvict() {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        val session = connectedSession()
        val lease = pool.adopt(creds("aging.example"), session)
        check(lease != null)
        lease.close()

        val realNow = System.currentTimeMillis()
        val aged = realNow - (SESSION_POOL_IDLE_TTL_MS + 120_000)
        val sessionsField = SshSessionPool::class.java.getDeclaredField("sessions").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val entries = (sessionsField.get(pool) as Map<String, Any>).values
        val entry = entries.single()
        entry.javaClass.getDeclaredField("lastUsedMs").apply { isAccessible = true }.setLong(entry, aged)

        // Just before expiry: kept. (The bug restamped lastUsedMs to realNow here.)
        pool.sweepIdle(nowMs = aged + SESSION_POOL_IDLE_TTL_MS - 50_000)
        verify(exactly = 0) { session.disconnect() }

        // Past expiry and past the sweep throttle: evicted, because the first sweep did not touch it.
        pool.sweepIdle(nowMs = aged + SESSION_POOL_IDLE_TTL_MS + 10_000)
        verify(exactly = 1) { session.disconnect() }
    }

    /**
     * An acquire paused after selecting the pooled entry (before its lease
     * increment) must not be handed a session the idle sweep then evicts:
     * the sweep must leave the entry pooled and connected.
     */
    @Test
    fun sweepCannotRetireASessionAnAcquireIsHandingOut() = runBlocking {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        val creds = creds("race.example")
        val session = connectedSession()
        val adopted = pool.adopt(creds, session)
        check(adopted != null)
        adopted.close()

        val realNow = System.currentTimeMillis()
        @Suppress("UNCHECKED_CAST")
        val entry = (SshSessionPool::class.java.getDeclaredField("sessions").apply { isAccessible = true }
            .get(pool) as Map<String, Any>).values.single()
        entry.javaClass.getDeclaredField("lastUsedMs").apply { isAccessible = true }
            .setLong(entry, realNow - SESSION_POOL_IDLE_TTL_MS - 120_000)
        // Keep the acquire's own sweep throttled out; the manual sweep below sets its own time.
        (SshSessionPool::class.java.getDeclaredField("lastSweepMs").apply { isAccessible = true }
            .get(pool) as AtomicLong).set(realNow)

        val acquirePaused = CompletableDeferred<Unit>()
        val releaseAcquire = CompletableDeferred<Unit>()
        val connectedCalls = AtomicInteger(0)
        every { session.isConnected } answers {
            if (connectedCalls.incrementAndGet() == 1) {
                acquirePaused.complete(Unit)
                runBlocking { releaseAcquire.await() }
            }
            true
        }
        val acquire = async(Dispatchers.IO) { pool.acquire(creds) }
        withTimeout(10_000) { acquirePaused.await() }

        val farFuture = realNow + SESSION_POOL_IDLE_TTL_MS + 60_000
        val sweep = async(Dispatchers.IO) { pool.sweepIdle(nowMs = farFuture) }
        // The sweep runs to completion while the acquire is still paused.
        withTimeout(10_000) { sweep.await() }
        releaseAcquire.complete(Unit)

        val lease = withTimeout(10_000) { acquire.await() }
        assertSame("the acquire was handed the pooled session", session, lease.session)
        withTimeout(10_000) { sweep.await() }
        verify(exactly = 0) { session.disconnect() }

        val again = pool.acquire(creds)
        assertSame("the entry is still the pooled one", session, again.session)
        again.close()
        lease.close()
    }

    /**
     * leaseSignedIn takes no per-key mutex. A lease it takes after the sweep's lease check but
     * before the removal must keep the entry pooled, not leave the caller on a session the pool
     * has dropped and will disconnect under it when the lease closes.
     */
    @Test
    fun aSignedInLeaseTakenMidSweepKeepsTheSessionPooled() = runBlocking {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        val creds = creds("signed.example")
        val session = connectedSession()
        checkNotNull(pool.adopt(creds, session)).close()

        val poolFile = "com.jetsetslow.omniterm.data.ssh.SshSessionPoolKt"
        val sweepPaused = CompletableDeferred<Unit>()
        val resumeSweep = CountDownLatch(1)
        mockkStatic(poolFile)
        try {
            // The sweep has claimed its lease and passed `leases == 1`; pause it at the expiry test.
            every { sessionPoolIdleExpired(any(), any(), any()) } answers {
                sweepPaused.complete(Unit)
                resumeSweep.await(10, TimeUnit.SECONDS)
                true
            }
            val farFuture = System.currentTimeMillis() + SESSION_POOL_IDLE_TTL_MS + 60_000
            val sweep = async(Dispatchers.IO) { pool.sweepIdle(nowMs = farFuture) }
            withTimeout(10_000) { sweepPaused.await() }

            val lease = checkNotNull(pool.leaseSignedIn(creds))
            resumeSweep.countDown()
            withTimeout(10_000) { sweep.await() }

            val again = pool.leaseSignedIn(creds)
            assertSame("the leased session is still the pooled one", session, again?.session)
            again?.close()
            lease.close()
            verify(exactly = 0) { session.disconnect() }
        } finally {
            resumeSweep.countDown()
            unmockkStatic(poolFile)
        }
    }

    /**
     * OC-U2-files-4: closeAll can retire the entry an acquire has just selected (between its
     * takeIf and its lease increment) because closeAll does not hold the per-key mutex. The
     * acquire must then retry selection under the per-key mutex and return the replacement
     * session, not fail with "pool was reset". The reset is driven from inside the selected
     * session's isConnected answer — exactly the selection call — and a replacement is adopted
     * in that same instant, also deterministically.
     */
    @Test
    fun acquireRetryingAfterCloseAllRetiresSelectedSessionReturnsReplacement() = runBlocking {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        val creds = creds("race.example")
        val old = mockk<Session>(relaxed = true)
        val replacement = connectedSession()
        var reset = false
        every { old.isConnected } answers {
            if (!reset) {
                reset = true
                pool.closeAll()
                pool.adopt(creds, replacement)?.close()
            }
            true
        }
        val firstLease = pool.adopt(creds, old)
        check(firstLease != null)
        firstLease.close()

        val lease = pool.acquire(creds)
        try {
            assertTrue("acquire returns the replacement session", lease.session === replacement)
        } finally {
            lease.close()
        }
    }

    @Test
    fun sweepBeforeExpiryKeepsSessions() {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        val session = connectedSession()
        val lease = pool.adopt(creds("fresh.example"), session)
        check(lease != null)
        lease.close()

        pool.sweepIdle(nowMs = System.currentTimeMillis())
        verify(exactly = 0) { session.disconnect() }
    }
}

package com.jetsetslow.omniterm.data.ssh

import com.jcraft.jsch.Session
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

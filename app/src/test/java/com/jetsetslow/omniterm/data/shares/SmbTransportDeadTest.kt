package com.jetsetslow.omniterm.data.shares

import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Only a dead transport may burn the warm SMB session (teardown + the once-only retry);
 * SMB status answers must surface as-is with the session kept.
 */
class SmbTransportDeadTest {
    @Test
    fun `an IO failure is a dead transport even while the share still reports connected`() {
        assertTrue(isSmbTransportDead(IOException("connection reset"), shareConnected = true))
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
                RuntimeException("Failed to send packet", IOException("Connection reset by peer")),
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

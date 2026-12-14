package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.SSH_AUTH_FAILURE_NEEDLES
import com.jetsetslow.omniterm.ui.SshConnectionFailure
import com.jetsetslow.omniterm.ui.classifySshConnectionFailure
import com.jetsetslow.omniterm.ui.isTerminalAuthFailure
import com.jetsetslow.omniterm.ui.sshFailureProvesEndpointUnreachable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A host whose tunnel cannot start is offline because of it, with the tunnel's reason (owner,
 * 2026-11-23, item 4). A tunnel that was not signed in, or not connected yet, read as a host that
 * answered: the host list said "Online", and the reason was lost.
 */
class TunnelDownClassificationTest {

    /** Every reason a tunnel gives for carrying nothing makes its host offline, and is kept to show. */
    @Test
    fun aHostWhoseTunnelCannotStartIsOfflineWithTheTunnelsReason() {
        val reasons = listOf(
            "Tunnel \"home\" could not start: the private key is not valid.",
            "Tunnel \"home\" is not signed in. Sign it in under Tools, VPN tunnels.",
            "Tunnel \"home\" is waiting for its tailnet's admin to approve this device.",
            "Tunnel \"home\" is not connected yet.",
            "This host's tunnel no longer exists. Pick another in the host's settings.",
            "The VPN tunnel picked for share \"media \"2\"\" no longer exists. Pick another in the share's settings, or None.",
        )
        val wrong = reasons.filterNot { reason ->
            val failure = classifySshConnectionFailure("SSH Error: $reason")
            sshFailureProvesEndpointUnreachable(failure) && failure.userMessage == reason
        }
        assertTrue("not offline with their reason: $wrong", wrong.isEmpty())
    }

    /** The host's own answers keep their meaning: a refused password is not a tunnel down. */
    @Test
    fun aHostsOwnFailureIsNotATunnelDown() {
        assertEquals(SshConnectionFailure.Authentication, classifySshConnectionFailure("SSH Error: Auth fail"))
        assertEquals(SshConnectionFailure.Refused, classifySshConnectionFailure("SSH Error: Connection refused"))
        assertFalse(sshFailureProvesEndpointUnreachable(classifySshConnectionFailure("SSH Error: Tunnels are fun")))
    }

    /**
     * OpenSSH's own refusal wordings ("Permission denied") classify as authentication, and the
     * reconnect stop-rule agrees: one shared needle list, so the surfaces cannot drift apart.
     */
    @Test
    fun permissionDeniedAndAuthenticationFailedAreAuthenticationEverywhere() {
        for (raw in listOf("Permission denied (publickey,password).", "Authentication failed")) {
            assertEquals(raw, SshConnectionFailure.Authentication, classifySshConnectionFailure("SSH Error: $raw"))
            assertTrue(raw, isTerminalAuthFailure(raw))
            assertFalse(
                "an auth refusal proves the endpoint answered: $raw",
                sshFailureProvesEndpointUnreachable(classifySshConnectionFailure(raw)),
            )
        }
        for (needle in SSH_AUTH_FAILURE_NEEDLES) {
            assertTrue(needle, isTerminalAuthFailure("prefix $needle suffix"))
            assertEquals(needle, SshConnectionFailure.Authentication, classifySshConnectionFailure(needle))
        }
    }
}

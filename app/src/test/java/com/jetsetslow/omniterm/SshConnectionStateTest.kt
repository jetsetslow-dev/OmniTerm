package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.SshConnectionFailure
import com.jetsetslow.omniterm.ui.SshConnectionPhase
import com.jetsetslow.omniterm.ui.TerminalConnectionState
import com.jetsetslow.omniterm.ui.classifySshConnectionFailure
import com.jetsetslow.omniterm.ui.classifySshConnectionPhase
import com.jetsetslow.omniterm.ui.parseRemoteTmuxSessionPresence
import com.jetsetslow.omniterm.ui.reachabilityAfterCancelledProbe
import com.jetsetslow.omniterm.ui.shouldProbeSshPortDirectly
import com.jetsetslow.omniterm.ui.sshFailureProvesEndpointUnreachable
import com.jetsetslow.omniterm.ui.sshFailureShouldMarkHostOffline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Test

class SshConnectionStateTest {
    @Test
    fun onlyAnExactTmuxAnswerCanDeleteRecoveryState() {
        assertThat(parseRemoteTmuxSessionPresence("yes\n")).isTrue()
        assertThat(parseRemoteTmuxSessionPresence("no")).isFalse()
        assertThat(parseRemoteTmuxSessionPresence("SSH Error: No route to host: no")).isNull()
        assertThat(parseRemoteTmuxSessionPresence("connection closed")).isNull()
    }

    @Test
    fun bastionHandshakeProgressesThroughTypedStateFlow() = runTest {
        val state = MutableStateFlow<TerminalConnectionState>(TerminalConnectionState.Idle)
        val observed = mutableListOf<TerminalConnectionState>()
        val collector = backgroundScope.launch {
            state.drop(1).take(5).toList(observed)
        }
        yield()

        state.value = TerminalConnectionState.Connecting(SshConnectionPhase.Connecting)
        yield()
        listOf(
            "Resolving target…",
            "Authenticating bastion…",
            "Authenticating target…",
            "Opening channel…",
        ).forEach { raw ->
            state.value = TerminalConnectionState.Connecting(
                classifySshConnectionPhase(raw, viaJumpHost = true),
            )
            yield()
        }
        collector.join()

        assertThat(observed).containsExactly(
            TerminalConnectionState.Connecting(SshConnectionPhase.Connecting),
            TerminalConnectionState.Connecting(SshConnectionPhase.Resolving),
            TerminalConnectionState.Connecting(SshConnectionPhase.AuthenticatingBastion),
            TerminalConnectionState.Connecting(SshConnectionPhase.AuthenticatingTarget),
            TerminalConnectionState.Connecting(SshConnectionPhase.OpeningChannel),
        ).inOrder()
    }

    @Test
    fun intermediateProxyFailuresMapToStableUiStates() {
        assertThat(classifySshConnectionFailure("Auth fail at proxy"))
            .isEqualTo(SshConnectionFailure.Authentication)
        assertThat(classifySshConnectionFailure("java.net.SocketTimeoutException: timeout"))
            .isEqualTo(SshConnectionFailure.Timeout)
        assertThat(classifySshConnectionFailure("No route to host"))
            .isEqualTo(SshConnectionFailure.NetworkUnreachable)
        assertThat(classifySshConnectionFailure("Broken pipe"))
            .isEqualTo(SshConnectionFailure.Dropped)
        // JSch's words when sshd drops the connection, as OpenSSH 9.8+ does after failed sign-ins.
        assertThat(classifySshConnectionFailure("SSH Error: connection is closed by foreign host"))
            .isEqualTo(SshConnectionFailure.Dropped)
    }

    @Test
    fun onlyDefinitiveAddressOrListenerFailuresMarkAHostUnreachable() {
        listOf(
            SshConnectionFailure.Refused,
            SshConnectionFailure.Timeout,
            SshConnectionFailure.HostNotFound,
            SshConnectionFailure.NetworkUnreachable,
        ).forEach { failure ->
            assertThat(sshFailureProvesEndpointUnreachable(failure)).isTrue()
        }

        listOf(
            SshConnectionFailure.Authentication,
            SshConnectionFailure.Dropped,
            SshConnectionFailure.HostKeyVerification,
            SshConnectionFailure.Unknown("algorithm negotiation failed"),
        ).forEach { failure ->
            assertThat(sshFailureProvesEndpointUnreachable(failure)).isFalse()
        }
    }

    @Test
    fun proxyAndJumpHostRoutesNeverUseTheDirectTargetProbe() {
        assertThat(shouldProbeSshPortDirectly("none")).isTrue()
        assertThat(shouldProbeSshPortDirectly("NONE")).isTrue()
        assertThat(shouldProbeSshPortDirectly("ssh")).isFalse()
        assertThat(shouldProbeSshPortDirectly("socks5")).isFalse()
        assertThat(shouldProbeSshPortDirectly("http")).isFalse()
        // A host behind a VPN tunnel is never dialled directly, not even to probe it.
        assertThat(shouldProbeSshPortDirectly("none", tunnelId = 3)).isFalse()
        assertThat(shouldProbeSshPortDirectly("none", tunnelId = null)).isTrue()
    }

    @Test
    fun aLiveInteractiveSessionAlwaysOutranksAProbeFailure() {
        assertThat(
            sshFailureShouldMarkHostOffline(
                SshConnectionFailure.Timeout,
                hasLiveSshSession = true,
            ),
        ).isFalse()
        assertThat(
            sshFailureShouldMarkHostOffline(
                SshConnectionFailure.Timeout,
                hasLiveSshSession = false,
            ),
        ).isTrue()
    }

    @Test
    fun aCancelledProbePutsBackTheStoredStatusAndNeverLeavesConnecting() {
        fun row(status: String, latency: Int) =
            ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture", status = status, lastLatency = latency)
        fun after(stored: ServerEntity, copy: ServerEntity, wasOnline: Boolean = false) =
            reachabilityAfterCancelledProbe(stored, copy, wasOnline)

        // The stored row wins over the caller's older copy, whichever way they differ.
        assertThat(after(stored = row("online", 12), copy = row("offline", 0))).isEqualTo("online" to 12)
        assertThat(after(stored = row("offline", 0), copy = row("online", 12))).isEqualTo("offline" to 0)
        // A row a refresh marked as being checked: what it was before that, as far as it is known.
        assertThat(after(stored = row("connecting", 0), copy = row("online", 12), wasOnline = true)).isEqualTo("online" to 12)
        assertThat(after(stored = row("connecting", 0), copy = row("connecting", 0), wasOnline = true)).isEqualTo("online" to 0)
        assertThat(after(stored = row("connecting", 0), copy = row("online", 12))).isEqualTo("online" to 12)
        assertThat(after(stored = row("connecting", 0), copy = row("offline", 0))).isEqualTo("offline" to 0)
        assertThat(after(stored = row("connecting", 0), copy = row("connecting", 0))).isEqualTo("offline" to 0)
        assertThat(after(stored = row("online", -1), copy = row("online", -1))).isEqualTo("online" to 0)
    }
}

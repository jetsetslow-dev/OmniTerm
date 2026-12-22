package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.decodeSessionNotificationPayload
import com.jetsetslow.omniterm.ui.encodeSessionNotificationPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionNotificationPayloadTest {
    @Test
    fun decode_preserves_server_names_with_pipe_characters() {
        val decoded = decodeSessionNotificationPayload("session-1\nprod|db|primary")

        assertEquals("session-1", decoded?.id)
        assertEquals("prod|db|primary", decoded?.name)
    }

    @Test
    fun encode_includes_connected_and_reconnecting_sessions_only() {
        val connected = ShellSession(1, "Alpha", IdleShell(), TerminalEmulator())
        val reconnecting = ShellSession(2, "Beta", IdleShell(), TerminalEmulator()).apply {
            isConnected = false
            reconnecting = true
        }
        val gone = ShellSession(3, "Gamma", IdleShell(), TerminalEmulator()).apply { isConnected = false }

        assertEquals(
            listOf("${connected.id}\nAlpha", "${reconnecting.id}\nBeta"),
            encodeSessionNotificationPayload(listOf(connected, reconnecting, gone)),
        )
    }

    @Test
    fun decode_rejects_legacy_or_blank_payloads() {
        assertNull(decodeSessionNotificationPayload("session-1|prod"))
        assertNull(decodeSessionNotificationPayload("\nprod"))
        assertNull(decodeSessionNotificationPayload(""))
    }
}

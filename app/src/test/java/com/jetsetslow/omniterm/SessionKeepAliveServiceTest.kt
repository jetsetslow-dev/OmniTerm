package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The background-session service, and so its wake lock, runs only while a session is connected or
 * reconnecting. Every path that marks a session disconnected goes through
 * [TerminalSessionManager.updateKeepaliveCount]; when nothing live is left it must end the service.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionKeepAliveServiceTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val shadow = shadowOf(application)

    @Before
    fun setUp() {
        TerminalSessionManager.init(application)
        TerminalSessionManager.clearAll()
        shadow.clearStartedServices()
        drainStoppedServices()
    }

    @After
    fun tearDown() {
        TerminalSessionManager.clearAll()
    }

    @Test
    fun aConnectedSessionKeepsTheService() {
        val session = session()
        TerminalSessionManager.addSession(session)
        session.isConnected = true

        TerminalSessionManager.updateKeepaliveCount()

        assertEquals(1, TerminalSessionManager.activeKeepaliveSessionsCount)
        assertNull("a live session keeps the service", shadow.nextStoppedService)
    }

    @Test
    fun aReconnectingSessionKeepsTheService() {
        val session = session()
        TerminalSessionManager.addSession(session)
        session.reconnecting = true

        TerminalSessionManager.updateKeepaliveCount()

        assertEquals(1, TerminalSessionManager.activeKeepaliveSessionsCount)
        assertNull("a reconnect in progress keeps the service", shadow.nextStoppedService)
    }

    /** Auto refresh off: the dropped session waits for the user's Reconnect tap. */
    @Test
    fun aSessionWaitingForManualReconnectEndsTheService() {
        val session = session()
        TerminalSessionManager.addSession(session)
        session.isConnected = false
        session.reconnecting = false
        session.disconnectError = "Connection lost. Auto refresh is off for this host."

        TerminalSessionManager.updateKeepaliveCount()

        assertEquals(0, TerminalSessionManager.activeKeepaliveSessionsCount)
        assertNotNull("nothing live is left", shadow.nextStoppedService)
    }

    /** A failed terminal write marks the session disconnected. */
    @Test
    fun aFailedWriteEndsTheService() {
        val session = session()
        TerminalSessionManager.addSession(session)
        session.isConnected = false
        session.disconnectError = "Could not send terminal input: Connection reset"

        TerminalSessionManager.updateKeepaliveCount()

        assertEquals(0, TerminalSessionManager.activeKeepaliveSessionsCount)
        assertNotNull("nothing live is left", shadow.nextStoppedService)
    }

    /** The host confirmed the tmux session is gone: it is closed, never reconnected. */
    @Test
    fun aLostTmuxSessionEndsTheService() {
        val session = session()
        TerminalSessionManager.addSession(session)
        session.tmuxSessionMissing = true
        session.isConnected = false
        session.reconnecting = false

        TerminalSessionManager.updateKeepaliveCount()

        assertEquals(0, TerminalSessionManager.activeKeepaliveSessionsCount)
        assertNotNull("nothing live is left", shadow.nextStoppedService)
    }

    private fun session(): ShellSession {
        val closed = MutableStateFlow(false)
        val transport = mockk<TerminalSession>()
        every { transport.output } returns emptyFlow()
        every { transport.closed } returns closed
        every { transport.exitStatus } returns MutableStateFlow(null)
        every { transport.remoteExited } returns MutableStateFlow(false)
        every { transport.close() } answers { closed.value = true }
        return ShellSession(7, "fixture", transport, TerminalEmulator(), id = "keep-alive")
    }

    private fun drainStoppedServices() {
        while (shadow.nextStoppedService != null) {
            // Each call removes one recorded stop; the setup's own stops must not count.
        }
    }
}

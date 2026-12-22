package com.jetsetslow.omniterm

import android.os.Looper
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.TerminalViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A published snapshot carries one row past the visible window, so the canvas can
 * draw the adjacent row during a fractional drag instead of a background strip:
 * the snapshot's row count is floor(height/cell), never height/cell plus one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TerminalSnapshotPublishRobolectricTest {

    @Test
    fun publishedSnapshotCarriesOneRowPastTheVisibleWindow() {
        val session = ShellSession(1, "Publish fixture", IdleShell(), TerminalEmulator(10, 4))
        synchronized(session.emulator) {
            session.emulator.feed((0 until 12).joinToString("") { "line-%02d\r\n".format(it) }.toByteArray())
        }
        // Scrolled to the top of a 5-row window with more rows below it.
        session.viewport.set(TerminalViewport(firstRow = 0, rowCount = 5, followTail = false))

        TerminalSessionManager.publishTerminalSnapshot(session)

        val deadline = System.currentTimeMillis() + 5_000
        while (session.terminalScreen.rows.size != 6 && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(0, session.terminalScreen.firstRow)
        assertEquals("visible rows plus the one drag row", 6, session.terminalScreen.rows.size)
        assertNull("nothing above the oldest row", session.terminalScreen.rowAbove)
    }

    /**
     * A drag toward older rows moves the content down and exposes the top edge: the snapshot
     * also carries the row just above the window for the canvas to draw there.
     */
    @Test
    fun publishedSnapshotCarriesTheRowAboveTheWindow() {
        val session = ShellSession(1, "Publish fixture", IdleShell(), TerminalEmulator(10, 4))
        synchronized(session.emulator) {
            session.emulator.feed((0 until 12).joinToString("") { "line-%02d\r\n".format(it) }.toByteArray())
        }
        session.viewport.set(TerminalViewport(firstRow = 3, rowCount = 5, followTail = false))

        TerminalSessionManager.publishTerminalSnapshot(session)

        val deadline = System.currentTimeMillis() + 5_000
        while (session.terminalScreen.firstRow != 3 && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(3, session.terminalScreen.firstRow)
        assertEquals("line-03", session.terminalScreen.rows.first().spans.joinToString("") { it.text }.trimEnd())
        assertEquals(
            "line-02",
            session.terminalScreen.rowAbove?.spans?.joinToString("") { it.text }?.trimEnd(),
        )
    }
}

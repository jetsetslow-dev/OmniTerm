package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.NavSnapshot
import com.jetsetslow.omniterm.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The tab and subtabs kept in saved state, so a process restart reopens them instead of Hosts. */
class NavSnapshotTest {
    private val tabs = listOf(Screen.Servers, Screen.Fleet, Screen.Monitor, Screen.Shell, Screen.SFTP, Screen.Infra, Screen.Tools)

    @Test
    fun theSnapshotKeepsTheTabAndSubtabsAndRejectsDamagedText() {
        val snapshot = NavSnapshot(Screen.Monitor, listOf(1, 2, 0, 3, 0, 1, 0))
        assertEquals(snapshot, NavSnapshot.decode(snapshot.encode()))
        assertNull(NavSnapshot.decode(null))
        assertNull(NavSnapshot.decode("NoSuchScreen,1"))
        assertNull(NavSnapshot.decode("Monitor,x"))
    }

    @Test
    fun theSnapshotNamesTheTabAScreenWasOpenedFrom() {
        assertEquals(Screen.Tools, NavSnapshot.tabOf(listOf(Screen.Servers, Screen.Tools, Screen.Alerts), tabs))
        assertEquals(Screen.Servers, NavSnapshot.tabOf(listOf(Screen.Servers, Screen.Settings), tabs))
    }
}

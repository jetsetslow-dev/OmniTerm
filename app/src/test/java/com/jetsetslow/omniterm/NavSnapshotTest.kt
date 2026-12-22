package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.NavLocation
import com.jetsetslow.omniterm.ui.NavSnapshot
import com.jetsetslow.omniterm.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The places Back returns through and the subtabs, kept in saved state so a process restart reopens them instead of Hosts. */
class NavSnapshotTest {
    private val tabs = listOf(Screen.Servers, Screen.Fleet, Screen.Monitor, Screen.Shell, Screen.SFTP, Screen.Infra, Screen.Tools)

    @Test
    fun theSnapshotKeepsThePlacesAndSubtabsAndRejectsDamagedText() {
        val snapshot = NavSnapshot(
            listOf(NavLocation(Screen.Servers), NavLocation(Screen.Monitor, 2), NavLocation(Screen.SFTP, 3)),
            listOf(1, 2, 0, 3, 0, 1, 0, 2),
            hostId = 7,
        )
        assertEquals(snapshot, NavSnapshot.decode(snapshot.encode()))
        val noHost = snapshot.copy(hostId = null)
        assertEquals(noHost, NavSnapshot.decode(noHost.encode()))
        assertNull(NavSnapshot.decode(null))
        assertNull(NavSnapshot.decode("Monitor,0"))
        assertNull(NavSnapshot.decode("NoSuchScreen:1/1/"))
        assertNull(NavSnapshot.decode("Monitor:x/1/"))
        assertNull(NavSnapshot.decode("Monitor:1/x/"))
        assertNull(NavSnapshot.decode("Monitor:1/1/x"))
        assertNull("saved before hosts were", NavSnapshot.decode("Monitor:1/1"))
    }

    @Test
    fun onlyBottomBarTabsSurviveARestart() {
        val history = listOf(
            NavLocation(Screen.Servers), NavLocation(Screen.Tools), NavLocation(Screen.Alerts, 1), NavLocation(Screen.Monitor, 2),
        )
        assertEquals(
            listOf(NavLocation(Screen.Servers), NavLocation(Screen.Tools), NavLocation(Screen.Monitor, 2)),
            NavSnapshot.placesToKeep(history, tabs),
        )
        assertEquals(listOf(NavLocation(Screen.Servers)), NavSnapshot.placesToKeep(listOf(NavLocation(Screen.Settings)), tabs))
    }
}

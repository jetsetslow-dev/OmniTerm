package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.BackHistory
import com.jetsetslow.omniterm.ui.NavLocation
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.folderBackFloor
import com.jetsetslow.omniterm.ui.isBelowFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Back returns to the previous screen or sub-tab (owner decision Dec 21). */
class BackHistoryTest {
    private fun at(screen: Screen, subtab: Int = 0) = NavLocation(screen, subtab)

    private fun BackHistory.screens() = entries.map { it.screen }

    @Test
    fun startsOnHostsWithNowhereToGoBack() {
        val history = BackHistory()
        assertEquals(listOf(at(Screen.Servers)), history.entries)
        assertNull(history.previous)
        assertNull(history.back())
    }

    @Test
    fun visitedPlacesComeBackNewestFirst() {
        val history = BackHistory()
        history.visit(at(Screen.Monitor))
        history.visit(at(Screen.SFTP))
        assertEquals(at(Screen.Monitor), history.back())
        assertEquals(at(Screen.Servers), history.back())
        assertNull(history.back())
        assertEquals(listOf(at(Screen.Servers)), history.entries)
    }

    @Test
    fun aSubTabIsAPlaceOfItsOwn() {
        val history = BackHistory()
        history.visit(at(Screen.Monitor, 0))
        history.visit(at(Screen.Monitor, 2))
        assertEquals(at(Screen.Monitor, 0), history.back())
    }

    @Test
    fun theCurrentPlaceIsNeverAddedTwiceInARow() {
        val history = BackHistory()
        assertFalse(history.visit(at(Screen.Servers)))
        assertTrue(history.visit(at(Screen.Tools)))
        assertFalse(history.visit(at(Screen.Tools)))
        assertEquals(listOf(Screen.Servers, Screen.Tools), history.screens())
        // The same screen again later is a new step.
        history.visit(at(Screen.Settings))
        history.visit(at(Screen.Tools))
        assertEquals(listOf(Screen.Servers, Screen.Tools, Screen.Settings, Screen.Tools), history.screens())
    }

    @Test
    fun aPlaceReachedByBackIsNotAddedAgain() {
        val history = BackHistory()
        history.visit(at(Screen.Tools))
        history.visit(at(Screen.Alerts))
        val previous = history.back()!!
        // The screen shown after Back is reported as visited again, as the UI does on every change.
        assertFalse(history.visit(previous))
        assertEquals(listOf(Screen.Servers, Screen.Tools), history.screens())
    }

    @Test
    fun theOldestPlacesAreDroppedBeyondTheLimit() {
        val history = BackHistory(limit = 4)
        (1..10).forEach { history.visit(at(Screen.Monitor, it)) }
        assertEquals(listOf(7, 8, 9, 10), history.entries.map { it.subtab })
        assertEquals(at(Screen.Monitor, 10), history.current)
        assertEquals(20, BackHistory.DEFAULT_LIMIT)
        val standard = BackHistory()
        (1..50).forEach { standard.visit(at(Screen.Fleet, it)) }
        assertEquals(20, standard.entries.size)
    }

    @Test
    fun aRedirectReplacesTheCurrentPlaceWithoutAStepAndLeavesNoDuplicate() {
        val history = BackHistory()
        history.visit(at(Screen.SFTP, 0))
        history.visit(at(Screen.SFTP, 1))
        history.replaceCurrent(at(Screen.SFTP, 0))
        assertEquals(listOf(at(Screen.Servers), at(Screen.SFTP, 0)), history.entries)
        history.reset(listOf(at(Screen.Monitor), at(Screen.Monitor), at(Screen.Tools)))
        assertEquals(listOf(at(Screen.Monitor), at(Screen.Tools)), history.entries)
        history.reset(emptyList())
        assertEquals(listOf(at(Screen.Servers)), history.entries)
    }

    /** Opened straight on a screen (a widget, a restart): Back shows Hosts, then offers to leave. */
    @Test
    fun theLastScreenLeftGoesBackToHostsBeforeLeavingTheApp() {
        val history = BackHistory()
        history.reset(listOf(at(Screen.Monitor, 2)))
        assertEquals(at(Screen.Servers), history.previous)
        assertEquals(at(Screen.Servers), history.back())
        assertEquals(listOf(at(Screen.Servers)), history.entries)
        assertNull(history.back())
    }

    @Test
    fun goingToAndFroBetweenTwoPlacesKeepsOneRoundTrip() {
        val history = BackHistory()
        repeat(10) {
            history.visit(at(Screen.Monitor))
            history.visit(at(Screen.SFTP))
        }
        assertEquals(listOf(Screen.Servers, Screen.Monitor, Screen.SFTP), history.screens())
        // Where the user is, and where Back goes, are right after every single step.
        history.visit(at(Screen.Monitor))
        assertEquals(at(Screen.Monitor), history.current)
        assertEquals(at(Screen.SFTP), history.back())
        assertEquals(at(Screen.Monitor), history.back())
        assertEquals(at(Screen.Servers), history.back())
    }

    @Test
    fun aClosedToolIsNotReopenedByBack() {
        val history = BackHistory()
        history.visit(at(Screen.Tools))
        history.visit(at(Screen.Network, 0))
        history.visit(at(Screen.Network, 2))
        history.closeTo(at(Screen.Tools))
        assertEquals(listOf(Screen.Servers, Screen.Tools), history.screens())
        // Opened from elsewhere, its arrow still shows Tools, and Back returns to that place.
        history.visit(at(Screen.Monitor))
        history.visit(at(Screen.Settings))
        history.closeTo(at(Screen.Tools))
        assertEquals(listOf(Screen.Servers, Screen.Tools, Screen.Monitor, Screen.Tools), history.screens())
        assertEquals(at(Screen.Monitor), history.back())
    }

    /** Files' Back climbs only the folders the user went down, never past the one they came in on. */
    @Test
    fun aFolderBrowserStopsAtTheFolderItOpenedOn() {
        var floor = folderBackFloor(null, "/home/me")
        assertFalse(isBelowFolder(floor, "/home/me"))
        floor = folderBackFloor(floor, "/home/me/docs/old")
        assertEquals("/home/me", floor)
        assertTrue(isBelowFolder(floor, "/home/me/docs/old"))
        // Moving elsewhere, up or by a bookmark, starts again from there.
        assertEquals("/home", folderBackFloor(floor, "/home"))
        assertEquals("/home/me2", folderBackFloor(floor, "/home/me2"))
        assertFalse(isBelowFolder("/home/me", "/home/me2"))
        assertTrue(isBelowFolder("/", "/etc"))
        assertFalse(isBelowFolder("/", "/"))
        assertFalse(isBelowFolder(null, "/etc"))
    }
}

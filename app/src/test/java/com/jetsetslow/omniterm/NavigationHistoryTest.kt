package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.historyAfterNavigatingTo
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where Back goes after moving between screens. */
class NavigationHistoryTest {
    private val tabs = listOf(Screen.Servers, Screen.Fleet, Screen.Monitor, Screen.Shell, Screen.SFTP, Screen.Infra, Screen.Tools)

    private fun walk(vararg screens: Screen): List<Screen> =
        screens.fold(listOf(Screen.Servers)) { history, screen -> historyAfterNavigatingTo(history, screen, tabs) }

    @Test
    fun swipingThroughTabsLeavesOnlyHostsBehindTheLastOne() {
        // Owner report Dec 21: Back walked back through every tab a swipe had passed.
        assertEquals(listOf(Screen.Servers, Screen.Infra), walk(Screen.Fleet, Screen.Monitor, Screen.Shell, Screen.SFTP, Screen.Infra))
    }

    @Test
    fun aScreenOpenedFromATabReturnsToThatTab() {
        assertEquals(listOf(Screen.Servers, Screen.Tools, Screen.Alerts), walk(Screen.Tools, Screen.Alerts))
        assertEquals(listOf(Screen.Servers, Screen.Settings), walk(Screen.Settings))
    }

    @Test
    fun anotherTabClosesWhatWasOpenAboveTheLastTab() {
        assertEquals(listOf(Screen.Servers, Screen.Monitor), walk(Screen.Tools, Screen.Alerts, Screen.Monitor))
    }

    @Test
    fun returningToAScreenOnTheStackClosesWhatIsAboveIt() {
        assertEquals(listOf(Screen.Servers, Screen.Tools), walk(Screen.Tools, Screen.Alerts, Screen.Tools))
        assertEquals(listOf(Screen.Servers), walk(Screen.Tools, Screen.Alerts, Screen.Servers))
    }
}

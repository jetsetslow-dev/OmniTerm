package com.jetsetslow.omniterm

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import com.jetsetslow.omniterm.ui.MenuAction
import com.jetsetslow.omniterm.ui.MenuGroup
import com.jetsetslow.omniterm.ui.Shortcut
import com.jetsetslow.omniterm.ui.ShortcutSplit
import com.jetsetslow.omniterm.ui.fittingButtons
import com.jetsetslow.omniterm.ui.splitShortcuts
import org.junit.Assert.assertEquals
import org.junit.Test

/** The toolbar rule: fill the width with buttons, and keep only what does not fit in the ⋮. */
class ShortcutRowTest {
    private fun action(name: String, icon: Boolean = true) =
        MenuAction(name, icon = if (icon) Icons.Filled.Home else null) {}

    private fun ShortcutSplit.shownNames() = shown.map {
        when (it) {
            is Shortcut.Single -> it.action.label
            is Shortcut.Menu -> "menu " + it.group.actions.joinToString("+") { a -> a.label }
        }
    }

    private fun ShortcutSplit.restNames() = rest.map { group -> group.actions.map { it.label } }

    private val go = MenuGroup(null, listOf(action("home"), action("up")))
    private val make = MenuGroup(1, listOf(action("folder"), action("file")))
    private val sort = MenuGroup(2, listOf(action("name", icon = false), action("size", icon = false)), icon = Icons.Filled.Home)

    @Test
    fun everythingIsAButtonWhenItAllFits() {
        val split = splitShortcuts(listOf(go, sort, make), 5)
        assertEquals(listOf("home", "up", "menu name+size", "folder", "file"), split.shownNames())
        assertEquals(emptyList<List<String>>(), split.restNames())
    }

    @Test
    fun theLastPlaceIsTheMoreMenuWhenItDoesNot() {
        val split = splitShortcuts(listOf(go, sort, make), 4)
        assertEquals(listOf("home", "up", "menu name+size"), split.shownNames())
        assertEquals(listOf(listOf("folder", "file")), split.restNames())
    }

    @Test
    fun aGroupThatDoesNotFitKeepsItsActionsInTheMenu() {
        val split = splitShortcuts(listOf(go, sort, make), 3)
        assertEquals(listOf("home", "up"), split.shownNames())
        assertEquals(listOf(listOf("name", "size"), listOf("folder", "file")), split.restNames())
    }

    @Test
    fun anActionWithoutAnIconIsOnlyInTheMenu() {
        val split = splitShortcuts(listOf(MenuGroup(null, listOf(action("a"), action("b", icon = false), action("c")))), 9)
        assertEquals(listOf("a", "c"), split.shownNames())
        assertEquals(listOf(listOf("b")), split.restNames())
    }

    @Test
    fun nothingIsLostWithNoRoomAtAll() {
        for (slots in 0..1) {
            val split = splitShortcuts(listOf(go, make), slots)
            assertEquals(emptyList<String>(), split.shownNames())
            assertEquals(listOf(listOf("home", "up"), listOf("folder", "file")), split.restNames())
        }
    }

    @Test
    fun wordButtonsFillTheLineAndOnlyTheRestGoesInTheMenu() {
        val widths = listOf(60, 60, 60)
        assertEquals("all fit, so no room is kept for a ⋮", 3, fittingButtons(widths, gap = 10, more = 50, room = 200))
        assertEquals("two and the ⋮", 2, fittingButtons(widths, gap = 10, more = 50, room = 199))
        assertEquals("two and the ⋮, to the last pixel", 2, fittingButtons(widths, gap = 10, more = 50, room = 190))
        assertEquals("one pixel less", 1, fittingButtons(widths, gap = 10, more = 50, room = 189))
        assertEquals("one is always shown", 1, fittingButtons(widths, gap = 10, more = 50, room = 20))
        assertEquals("nothing to show", 0, fittingButtons(emptyList(), gap = 10, more = 50, room = 20))
    }
}

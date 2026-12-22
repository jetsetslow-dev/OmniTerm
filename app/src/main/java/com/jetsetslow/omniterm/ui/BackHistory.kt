package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Where the user is: a screen and, on screens with sub-tabs, the sub-tab shown (0 elsewhere). */
data class NavLocation(val screen: Screen, val subtab: Int = 0)

/**
 * Everything Back does after dialogs, menus and selections are closed: return to the screen, or
 * the sub-tab of a screen, the user was on before. One list, newest last; the last entry is where
 * the user is now.
 *
 * - [visit] adds a place, unless it is the current one (no consecutive duplicates). Going back and
 *   forth between two places keeps one round trip, so leaving takes two presses, not twenty.
 * - [back] drops the current place and returns the one before it. Because that place is then the
 *   current one, a screen opened by Back is never added again. When nothing is left before a
 *   screen, Back goes to [home] first: OmniTerm is always left from Hosts.
 * - The oldest places are dropped beyond [limit].
 * - A redirect the user did not ask for (a restored backup, a screen put back after the process
 *   died) uses [reset] and leaves no trail.
 */
class BackHistory(private val limit: Int = DEFAULT_LIMIT, private val home: NavLocation = NavLocation(Screen.Servers)) {
    init {
        require(limit >= 2) { "a history needs room for the current place and one to return to" }
    }

    var entries: List<NavLocation> by mutableStateOf(listOf(home))
        private set

    val current: NavLocation get() = entries.last()

    /** Where [back] goes; null on [home] with nothing before it, when Back should offer to exit. */
    val previous: NavLocation? get() = entries.getOrNull(entries.size - 2) ?: home.takeIf { current != home }

    /** Records [location] as the new current place. Returns false when it already was. */
    fun visit(location: NavLocation): Boolean {
        if (location == current) return false
        val next = entries + location
        val repeatsLastTwo = next.size >= 4 && next.takeLast(2) == next.dropLast(2).takeLast(2)
        entries = (if (repeatsLastTwo) next.dropLast(2) else next).takeLast(limit)
        return true
    }

    /** Drops the current place and returns the one now current, or null when there is nothing to return to. */
    fun back(): NavLocation? {
        val place = previous ?: return null
        entries = entries.dropLast(1).ifEmpty { listOf(place) }
        return place
    }

    /**
     * Closes the current screen, whatever sub-tabs it went through, and lands on [parent], for the
     * back arrow of a tool: Back from there never opens the screen just closed.
     */
    fun closeTo(parent: NavLocation) {
        val screen = current.screen
        val before = entries.dropLastWhile { it.screen == screen }
        reset(if (before.lastOrNull()?.screen == parent.screen) before else before + parent)
    }

    /** Replaces the whole history with [places] (bounded, no consecutive duplicates; [home] when empty). */
    fun reset(places: List<NavLocation>) {
        val clean = places.fold(emptyList<NavLocation>()) { kept, place -> if (kept.lastOrNull() == place) kept else kept + place }
        entries = clean.takeLast(limit).ifEmpty { listOf(home) }
    }

    /** Swaps the current place for [location] (a redirect within a screen), leaving no extra step behind. */
    fun replaceCurrent(location: NavLocation) = reset(entries.dropLast(1) + location)

    companion object {
        const val DEFAULT_LIMIT = 20
    }
}

/**
 * The folder a file browser's Back stops at, once it shows [opened]: the one the user came in on
 * ([floor]) while they are inside it, else the folder they moved to. Back goes up only through
 * folders the user went down, never to parents of the first one, which they have not seen.
 */
internal fun folderBackFloor(floor: String?, opened: String): String =
    if (floor != null && (opened.trimEnd('/') == floor.trimEnd('/') || isBelowFolder(floor, opened))) floor else opened

/** Whether [path] is inside [folder] at any depth. */
internal fun isBelowFolder(folder: String?, path: String): Boolean =
    folder != null && path.trimEnd('/').startsWith(folder.trimEnd('/') + "/")

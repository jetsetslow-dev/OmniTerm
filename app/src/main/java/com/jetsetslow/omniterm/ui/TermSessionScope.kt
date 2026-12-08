package com.jetsetslow.omniterm.ui

/**
 * Whose sessions Term's list shows (owner, 2026-12-01: "an option all to see all connected and
 * backgrounded terminals which should be the default"). A new session, and its tmux choice, are
 * still for the host shown either way.
 */
enum class TermSessionScope(val settingValue: String) {
    /** Every host's live and resumable sessions, whichever host is shown: the default. */
    All("all"),

    /** The shown host's own sessions, in the same list as [All]'s, even when it has none (owner, 2026-12-08). */
    ThisHost("host");

    companion object {
        fun fromSetting(value: String?): TermSessionScope = entries.firstOrNull { it.settingValue == value } ?: All
    }
}

/** The ones of [this] (sessions of any host, by [serverId]) Term's list shows for host [hostId] under [scope]. */
internal fun <T> List<T>.inTermScope(scope: TermSessionScope, hostId: Int, serverId: (T) -> Int): List<T> =
    if (scope == TermSessionScope.All) this else filter { serverId(it) == hostId }

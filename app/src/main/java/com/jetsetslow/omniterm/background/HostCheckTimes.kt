package com.jetsetslow.omniterm.background

import android.content.Context

/**
 * When each host was last checked, whatever the check found. A stored reading only says when a host
 * last answered, so without this the widget cannot tell "offline, checked just now" from "not
 * checked for hours".
 */
object HostCheckTimes {
    private const val PREFS = "host_check_times"

    fun record(context: Context, serverId: Int, at: Long = System.currentTimeMillis()) {
        if (serverId > 0) prefs(context).edit().putLong(serverId.toString(), at).apply()
    }

    /** Host id to the time of its last check; a host never checked is not in it. */
    fun all(context: Context): Map<Int, Long> = prefs(context).all.mapNotNull { (id, at) ->
        val serverId = id.toIntOrNull() ?: return@mapNotNull null
        (at as? Long)?.let { serverId to it }
    }.toMap()

    /** Forgets every time: for the app's start, which sets each host's state back to not known. */
    fun clear(context: Context) = prefs(context).edit().clear().apply()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

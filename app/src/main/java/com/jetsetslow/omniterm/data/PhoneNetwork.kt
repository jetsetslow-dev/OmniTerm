package com.jetsetslow.omniterm.data

import android.content.Context
import android.net.ConnectivityManager

/**
 * Whether the phone has a network at all. Without one every host and endpoint looks down, so a
 * check records nothing rather than report about all of them. Unknown counts as yes, so a platform
 * quirk cannot silence alerts.
 */
internal fun phoneHasNetwork(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
    cm.activeNetwork != null
}.getOrDefault(true)

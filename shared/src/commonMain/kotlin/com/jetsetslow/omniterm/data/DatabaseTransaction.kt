package com.jetsetslow.omniterm.data

/** Runs [block] as one write: all of it is saved, or nothing when it fails. One inside another joins it. */
expect suspend fun <T> AppDatabase.transaction(block: suspend () -> T): T

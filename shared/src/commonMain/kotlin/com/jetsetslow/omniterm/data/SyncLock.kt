package com.jetsetslow.omniterm.data

/**
 * A lock for short, non-suspending work. Like Java's `synchronized`, whoever holds it may take it
 * again: work published under it can start the next request.
 */
internal expect class SyncLock() {
    fun <T> withLock(block: () -> T): T
}

/** Milliseconds on a clock that never jumps; only differences mean anything. */
internal expect fun monotonicNowMs(): Long

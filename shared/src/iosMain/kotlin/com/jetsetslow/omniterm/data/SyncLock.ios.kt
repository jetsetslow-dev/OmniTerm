package com.jetsetslow.omniterm.data

import platform.Foundation.NSLock
import kotlin.time.TimeSource

internal actual class SyncLock {
    private val lock = NSLock()
    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

private val monotonicStart = TimeSource.Monotonic.markNow()

internal actual fun monotonicNowMs(): Long = monotonicStart.elapsedNow().inWholeMilliseconds

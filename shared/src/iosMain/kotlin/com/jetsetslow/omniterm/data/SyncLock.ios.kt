package com.jetsetslow.omniterm.data

import platform.Foundation.NSLock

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

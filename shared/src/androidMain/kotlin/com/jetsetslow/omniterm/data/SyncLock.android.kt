package com.jetsetslow.omniterm.data

internal actual class SyncLock {
    actual fun <T> withLock(block: () -> T): T = synchronized(this, block)
}

internal actual fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000

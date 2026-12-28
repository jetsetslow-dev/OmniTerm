package com.jetsetslow.omniterm.data

internal expect class SyncLock() {
    fun <T> withLock(block: () -> T): T
}

internal expect fun monotonicNowMs(): Long

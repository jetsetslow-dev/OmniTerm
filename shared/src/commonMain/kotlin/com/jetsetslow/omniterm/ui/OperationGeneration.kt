package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.SyncLock

/**
 * Platform-neutral latest-operation-wins coordination.
 *
 * Long-running UI work often cannot be cancelled once it has crossed into a platform API.  A
 * generation token still prevents an older completion from replacing the result of a newer user
 * request.  Keeping this free of Android and Compose types makes the policy directly portable to
 * a shared Kotlin/iOS presentation layer.
 */
class OperationGeneration<Key> {
    private val generations = mutableMapOf<Key, Long>()
    private val lock = SyncLock()

    fun begin(keys: Collection<Key>): Map<Key, Long> =
        lock.withLock {
            keys.associateWith { key ->
                val next = (generations[key] ?: 0L) + 1L
                generations[key] = next
                next
            }
        }

    fun isCurrent(key: Key, generation: Long): Boolean = lock.withLock { generations[key] == generation }

    /** Runs publication atomically with respect to [begin], closing the check-then-publish race. */
    fun publishIfCurrent(key: Key, generation: Long, publish: () -> Unit): Boolean =
        lock.withLock {
            if (generations[key] != generation) return@withLock false
            publish()
            true
        }

    fun forget(keys: Collection<Key>) {
        lock.withLock { keys.forEach(generations::remove) }
    }
}

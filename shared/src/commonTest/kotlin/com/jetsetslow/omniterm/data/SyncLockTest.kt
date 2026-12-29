package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.ui.OperationGeneration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The lock shared code uses on both platforms. A lock that cannot be taken again hangs these tests. */
class SyncLockTest {

    @Test
    fun whoeverHoldsTheLockMayTakeItAgain() {
        val lock = SyncLock()
        assertEquals(3, lock.withLock { lock.withLock { 3 } })
    }

    @Test
    fun aFailureLetsTheLockGo() {
        val lock = SyncLock()
        assertFailsWith<IllegalStateException> { lock.withLock { error("no") } }
        assertEquals(1, lock.withLock { 1 })
    }

    @Test
    fun workPublishedMayStartTheNextRequest() {
        val generations = OperationGeneration<Int>()
        val first = generations.begin(listOf(7)).getValue(7)
        var second = 0L

        assertTrue(generations.publishIfCurrent(7, first) { second = generations.begin(listOf(7)).getValue(7) })

        assertFalse(generations.isCurrent(7, first))
        assertTrue(generations.isCurrent(7, second))
    }
}

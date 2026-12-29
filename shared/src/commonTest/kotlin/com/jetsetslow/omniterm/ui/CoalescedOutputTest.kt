package com.jetsetslow.omniterm.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoalescedOutputTest {

    /** iOS counts from the clock's first use, so the first chunk often comes at 0. */
    @Test
    fun theFirstChunkIsPublishedAtOnceOnAClockThatStartsAtZero() {
        var now = 0L
        val buffer = CoalescedOutputBuffer(maxChars = 100, minPublishMs = 250, nowMs = { now })

        assertTrue(buffer.append("a"))
        assertEquals("a", buffer.takeForPublish())
        now = 249
        assertFalse(buffer.append("b"))
        now = 250
        assertTrue(buffer.append("c"))
        assertEquals("abc", buffer.takeForPublish())

        buffer.reset()
        assertTrue(buffer.append("d"))
        assertEquals("d", buffer.takeForPublish())
    }
}

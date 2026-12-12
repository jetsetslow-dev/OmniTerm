package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.CoalescedOutputBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The broadcast builder pattern, extracted: chunks buffer off-main and publish at most every
 * 250 ms, cap-trimmed at publish. A flood of chunks must therefore bound the publish count —
 * publishing snapshot state per chunk is what this exists to stop.
 */
class CoalescedOutputBufferTest {

    @Test
    fun aFloodOfChunksPublishesOnlyEveryInterval() {
        var now = 1_000L
        val buffer = CoalescedOutputBuffer(maxChars = 200_000, nowMs = { now })
        var shouldPublish = 0
        repeat(10_000) {
            now += 1 // 1 ms per chunk: 10 s of stream at 250 ms publishes
            if (buffer.append("x")) {
                shouldPublish++
                assertTrue(buffer.takeForPublish() != null)
            }
        }
        // First chunk publishes at once, then one per 250 ms window (plus the trailing one the
        // caller flushes): never per chunk.
        assertTrue("publishes bounded, was $shouldPublish", shouldPublish in 38..42)
        assertEquals(shouldPublish, buffer.publishCount)
        // The trailing chunks are still there for the final flush.
        assertTrue(buffer.isDirty())
        assertEquals(10_000, buffer.takeForPublish()?.length)
        assertEquals(shouldPublish + 1, buffer.publishCount)
        assertNull("nothing left to publish", buffer.takeForPublish())
    }

    @Test
    fun theCapTrimsAtPublishKeepingTheTail() {
        var now = 1_000L
        val buffer = CoalescedOutputBuffer(maxChars = 10, nowMs = { now })
        assertTrue(buffer.append("0123456789"))
        now = 2_000L
        assertTrue(buffer.append("ABCDEF"))
        assertEquals("prior content is kept, head trimmed at publish", "6789ABCDEF", buffer.takeForPublish())
        assertTrue(buffer.truncated)
        assertFalse(buffer.isDirty())
    }

    @Test
    fun resetStartsOverAndPublishesAtOnce() {
        var now = 5_000L
        val buffer = CoalescedOutputBuffer(maxChars = 100, nowMs = { now })
        assertTrue(buffer.append("old"))
        buffer.takeForPublish()
        buffer.reset()
        assertEquals("", buffer.currentText())
        assertFalse(buffer.truncated)
        // Same instant, but a fresh stream's first chunk publishes immediately.
        assertTrue(buffer.append("new"))
        assertEquals("new", buffer.takeForPublish())
    }

    @Test
    fun replaceWithSyncsAlreadyPublishedText() {
        val buffer = CoalescedOutputBuffer(maxChars = 100, nowMs = { 0L })
        buffer.append("streamed")
        buffer.replaceWith("set directly", truncatedFlag = true)
        assertFalse(buffer.isDirty())
        assertTrue(buffer.truncated)
        assertEquals("set directly", buffer.currentText())
        buffer.appendDirect("!")
        assertEquals("set directly!", buffer.takeForPublish())
    }
}

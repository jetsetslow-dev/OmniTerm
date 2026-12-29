package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.SyncLock
import com.jetsetslow.omniterm.data.monotonicNowMs

/** How often a broadcast host's buffered output is published to its card at most. */
const val BROADCAST_PUBLISH_MS = 250L

/**
 * One stream's buffered output, published to snapshot-backed UI state at most every
 * [minPublishMs]: chunks append to a [StringBuilder] (thread-safe, called from the IO
 * dispatcher), and [takeForPublish] hands out the whole buffered text — cap-trimmed to its
 * last [maxChars] at publish time — for the caller to assign. This is the Fleet broadcast
 * card pattern (per-host builders, 250 ms publishes) extracted so the shared action panel
 * and the automation run dialog coalesce the same way instead of publishing snapshot state
 * on every chunk, which flooded recomposition on a verbose stream.
 */
class CoalescedOutputBuffer(
    private val maxChars: Int,
    private val minPublishMs: Long = BROADCAST_PUBLISH_MS,
    private val nowMs: () -> Long = ::monotonicNowMs,
) {
    private val lock = SyncLock()
    private val builder = StringBuilder()
    private var dirty = false
    /** Null until the first publish: a clock may start at 0, and the first chunk never waits. */
    private var lastPublishAt: Long? = null

    /** True once a publish had to drop the head of the buffer to fit [maxChars]. */
    var truncated = false
        private set

    /** How many publishes this buffer has handed out (the flood test bounds this). */
    var publishCount = 0
        private set

    /** Append [chunk]; true when the caller should publish now (first chunk, or the interval elapsed). */
    fun append(chunk: String): Boolean = lock.withLock {
        if (chunk.isEmpty()) return@withLock false
        builder.append(chunk)
        dirty = true
        lastPublishAt?.let { nowMs() - it >= minPublishMs } ?: true
    }

    /** Append without the publish decision (a note added at the end, published by the caller). */
    fun appendDirect(chunk: String) = lock.withLock {
        if (chunk.isEmpty()) return@withLock
        builder.append(chunk)
        dirty = true
    }

    /** Drops trailing whitespace (the outcome line is appended after a blank line). */
    fun trimEnd() = lock.withLock {
        while (builder.isNotEmpty() && builder[builder.length - 1].isWhitespace()) {
            builder.deleteRange(builder.length - 1, builder.length)
        }
    }

    /**
     * The buffered text to publish now, or null when nothing arrived since the last publish.
     * Trims to the last [maxChars] here, at publish, rather than on every chunk.
     */
    fun takeForPublish(): String? = lock.withLock {
        if (!dirty) return@withLock null
        dirty = false
        lastPublishAt = nowMs()
        publishCount++
        currentTextLocked()
    }

    /** The buffered text as it would publish now (head-trimmed copy), dirty or not. */
    fun currentText(): String = lock.withLock { currentTextLocked() }

    /** Whether unpublished chunks are waiting (a trailing publish should deliver them). */
    fun isDirty(): Boolean = lock.withLock { dirty }

    /** Replaces the buffer with [text] (already-published state, e.g. a card set directly). */
    fun replaceWith(text: String, truncatedFlag: Boolean = false) = lock.withLock {
        builder.clear()
        builder.append(text)
        dirty = false
        truncated = truncatedFlag
    }

    /** Starts over: empty, clean, untruncated, and the next chunk publishes at once. */
    fun reset() = lock.withLock {
        builder.clear()
        dirty = false
        truncated = false
        lastPublishAt = null
    }

    private fun currentTextLocked(): String {
        if (builder.length > maxChars) {
            builder.deleteRange(0, builder.length - maxChars)
            truncated = true
        }
        return builder.toString()
    }
}

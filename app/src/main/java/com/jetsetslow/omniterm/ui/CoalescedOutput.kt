package com.jetsetslow.omniterm.ui

/**
 * One stream's buffered output, published to snapshot-backed UI state at most every
 * [minPublishMs]: chunks append to a [StringBuilder] (thread-safe, called from the IO
 * dispatcher), and [takeForPublish] hands out the whole buffered text — cap-trimmed to its
 * last [maxChars] at publish time — for the caller to assign. This is the Fleet broadcast
 * card pattern (per-host builders, 250 ms publishes) extracted so the shared action panel
 * and the automation run dialog coalesce the same way instead of publishing snapshot state
 * on every chunk, which flooded recomposition on a verbose stream.
 */
internal class CoalescedOutputBuffer(
    private val maxChars: Int,
    private val minPublishMs: Long = BROADCAST_PUBLISH_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val builder = StringBuilder()
    private var dirty = false
    private var lastPublishAt = 0L

    /** True once a publish had to drop the head of the buffer to fit [maxChars]. */
    var truncated = false
        private set

    /** How many publishes this buffer has handed out (the flood test bounds this). */
    var publishCount = 0
        private set

    /** Append [chunk]; true when the caller should publish now (first chunk, or the interval elapsed). */
    @Synchronized
    fun append(chunk: String): Boolean {
        if (chunk.isEmpty()) return false
        builder.append(chunk)
        dirty = true
        return nowMs() - lastPublishAt >= minPublishMs
    }

    /** Append without the publish decision (a note added at the end, published by the caller). */
    @Synchronized
    fun appendDirect(chunk: String) {
        if (chunk.isEmpty()) return
        builder.append(chunk)
        dirty = true
    }

    /** Drops trailing whitespace (the outcome line is appended after a blank line). */
    @Synchronized
    fun trimEnd() {
        while (builder.isNotEmpty() && builder[builder.length - 1].isWhitespace()) {
            builder.deleteCharAt(builder.length - 1)
        }
    }

    /**
     * The buffered text to publish now, or null when nothing arrived since the last publish.
     * Trims to the last [maxChars] here, at publish, rather than on every chunk.
     */
    @Synchronized
    fun takeForPublish(): String? {
        if (!dirty) return null
        dirty = false
        lastPublishAt = nowMs()
        publishCount++
        return currentTextLocked()
    }

    /** The buffered text as it would publish now (head-trimmed copy), dirty or not. */
    @Synchronized
    fun currentText(): String = currentTextLocked()

    /** Whether unpublished chunks are waiting (a trailing publish should deliver them). */
    @Synchronized
    fun isDirty(): Boolean = dirty

    /** Replaces the buffer with [text] (already-published state, e.g. a card set directly). */
    @Synchronized
    fun replaceWith(text: String, truncatedFlag: Boolean = false) {
        builder.replace(0, builder.length, text)
        dirty = false
        truncated = truncatedFlag
    }

    /** Starts over: empty, clean, untruncated, and the next chunk publishes at once. */
    @Synchronized
    fun reset() {
        builder.setLength(0)
        dirty = false
        truncated = false
        lastPublishAt = 0L
    }

    private fun currentTextLocked(): String {
        if (builder.length > maxChars) {
            builder.delete(0, builder.length - maxChars)
            truncated = true
        }
        return builder.toString()
    }
}

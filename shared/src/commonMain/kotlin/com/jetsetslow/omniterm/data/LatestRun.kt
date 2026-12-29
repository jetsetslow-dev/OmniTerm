package com.jetsetslow.omniterm.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Runs one job at a time without losing a request. Asked while idle, it starts at once. Asked while
 * a run is going, it runs the latest request once more when that run ends, however many came in.
 *
 * "Skip if a job is active" loses the request instead: a check rule added while a round was
 * reading the rules waited for the next poll, and a release build's test failed on that wait.
 */
class LatestRun(
    private val scope: CoroutineScope,
    private val context: CoroutineContext = EmptyCoroutineContext,
) {
    private val lock = SyncLock()
    private var running = false
    private var next: (suspend () -> Unit)? = null
    private val _busy = MutableStateFlow(false)

    /** True from a request until its run, and any request queued behind it, has ended. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun request(block: suspend () -> Unit) {
        val shouldStart = lock.withLock {
            if (running) {
                next = block
                false
            } else {
                running = true
                _busy.value = true
                true
            }
        }
        if (!shouldStart) return
        scope.launch(context) {
            var current: (suspend () -> Unit)? = block
            while (current != null) {
                current()
                current = lock.withLock {
                    next.also { next = null; if (it == null) { running = false; _busy.value = false } }
                }
            }
        }.invokeOnCompletion { cause ->
            // Cancelled or failed, possibly before it started: the next request starts afresh.
            if (cause != null) lock.withLock { running = false; next = null; _busy.value = false }
        }
    }
}

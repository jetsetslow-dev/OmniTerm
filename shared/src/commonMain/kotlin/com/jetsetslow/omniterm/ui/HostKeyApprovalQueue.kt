package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest
import com.jetsetslow.omniterm.data.ssh.HostKeyQuestionPhase

/**
 * First-connect host-key questions, shown one at a time: the first fleet probe can ask several at
 * once. [onShown] gets the question to show, or null for none.
 *
 * Only the user's answer to the question on screen can trust a key. A question that leaves any
 * other way (its time limit, its connection cancelled, its host removed, [close]) is refused, and
 * the next one is shown. Main thread only.
 */
class HostKeyApprovalQueue(private val onShown: (HostKeyApprovalRequest?) -> Unit) {
    private var shown: HostKeyApprovalRequest? = null
    private val waiting = ArrayDeque<HostKeyApprovalRequest>()
    private var closed = false

    /** Shows [request], or keeps it, with its time limit on hold, until those before it are done. */
    fun ask(request: HostKeyApprovalRequest) {
        when {
            closed -> request.deferred.complete(false)
            request.deferred.isCompleted -> Unit
            shown == null -> show(request)
            else -> {
                request.currentPhase.value = HostKeyQuestionPhase.WAITING
                waiting.addLast(request)
            }
        }
    }

    /**
     * The user's answer to [request]. False, and nothing happens, when [request] is no longer the
     * one shown or already ended: a late tap must never answer the question that took its place.
     */
    fun answer(request: HostKeyApprovalRequest, approved: Boolean): Boolean {
        if (shown !== request) return false
        val answered = request.deferred.complete(approved)
        showNext()
        return answered
    }

    /** Refuses [request] if it is still open, and takes it off the screen or out of the queue. */
    fun withdraw(request: HostKeyApprovalRequest) {
        request.deferred.complete(false)
        if (shown === request) showNext() else waiting.removeAll { it === request }
    }

    /** [withdraw]s every question [matches] picks, such as those of a host that was removed. */
    fun withdrawAll(matches: (HostKeyApprovalRequest) -> Boolean) {
        // The waiting ones first, so none of them is shown for a moment on the way out.
        (waiting.filter(matches) + listOfNotNull(shown?.takeIf(matches))).forEach(::withdraw)
    }

    /** Refuses every question, and any asked from now on. */
    fun close() {
        closed = true
        withdrawAll { true }
    }

    private fun showNext() {
        var next = waiting.removeFirstOrNull()
        while (next != null && next.deferred.isCompleted) next = waiting.removeFirstOrNull()
        show(next)
    }

    private fun show(request: HostKeyApprovalRequest?) {
        shown = request
        onShown(request)
        request?.currentPhase?.value = HostKeyQuestionPhase.SHOWN
    }
}

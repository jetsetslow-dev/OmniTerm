package com.jetsetslow.omniterm.ui

/**
 * Routes touch-scroll gestures that start at the live tail of a terminal session.
 *
 * A plain shell scrolls the LOCAL buffer (scrollback exists locally). A full-screen TUI on the
 * pane's alternate screen has no terminal-side history at all — the app owns its own scrolling,
 * and the one thing virtually every TUI understands is PageUp/PageDown (pagers, editors,
 * interactive CLIs alike). So: while a TUI owns the pane, drags are converted into page-key
 * presses; otherwise the drag falls through to the local viewport.
 *
 * Which world we're in ("TUI or shell?") can require an asynchronous answer (a side-channel tmux
 * `#{alternate_on}` query for regular-attach sessions), so the router buffers the first deltas of
 * a gesture until [resolve] is called, then either replays them into the local scroll or converts
 * them into pages. If the answer is slow the caller may [replayBufferedLocally] optimistically
 * after a short slop timeout and then [resolve] late mid-gesture: a late TUI answer switches the
 * remaining deltas to pages instead of freezing the gesture on the buffered pixels. Pure and
 * synchronous by design — the caller owns timers and I/O — so the regression-prone gesture math
 * stays unit-testable (same rationale as [TerminalViewportState]).
 *
 * Sign convention matches [TerminalViewportState.consumeScroll]: deltaPx > 0 = content pulled
 * down = revealing older content = PageUp.
 */
class TuiScrollRouter {

    sealed interface Action {
        /** Routing unresolved: the delta was buffered; caller consumes the touch event. */
        object Buffered : Action

        /** Local-shell route: the caller feeds [deltaPx] into the local viewport scroll. */
        data class Local(val deltaPx: Float) : Action

        /** TUI route: send [count] PageUp ([up] = true) or PageDown presses. Zero count = consumed. */
        data class Pages(val up: Boolean, val count: Int) : Action
    }

    private enum class Route { IDLE, PENDING, TUI, LOCAL }

    private var route = Route.IDLE
    private var bufferedPx = 0f
    private var pageRemainderPx = 0f
    /** True while the LOCAL route came from an optimistic timeout replay, not a real answer. */
    private var optimisticLocal = false
    /** True once this gesture has emitted at least one page (later pages use the full pagePx). */
    private var firstPageEmitted = false

    /** True while a gesture is being buffered waiting on [resolve]. */
    val awaitingResolution: Boolean get() = route == Route.PENDING

    /** True while the TUI route is active (drags page the remote app, not the local buffer). */
    val routedToTui: Boolean get() = route == Route.TUI

    /** True when no gesture is in flight — the next tail delta may start a new PENDING gesture. */
    val isIdle: Boolean get() = route == Route.IDLE

    /**
     * Feed one scroll delta. Call only for gestures the caller deems eligible (session connected,
     * gesture began at the live tail). [pagePx] is how many pixels of drag equal one page press;
     * [firstPagePx] is the smaller drag that earns the *first* page of a gesture (a couple of
     * rows, so a TUI answers a short swipe immediately instead of after most of a screen), after
     * which [pagePx] applies. The first delta of an idle router starts a PENDING gesture; the
     * caller must then arrange for [resolve] to be called (or [replayBufferedLocally] on a short
     * timeout, or [reset] on failure/session switch).
     */
    fun onDelta(deltaPx: Float, pagePx: Float, firstPagePx: Float = pagePx): Action = when (route) {
        Route.IDLE -> {
            route = Route.PENDING
            bufferedPx = deltaPx
            pageRemainderPx = 0f
            optimisticLocal = false
            firstPageEmitted = false
            Action.Buffered
        }
        Route.PENDING -> {
            bufferedPx += deltaPx
            Action.Buffered
        }
        Route.LOCAL -> Action.Local(deltaPx)
        Route.TUI -> emitPages(deltaPx, pagePx, firstPagePx)
    }

    /**
     * Deliver the routing answer for the pending gesture. Returns the action for the buffered
     * deltas: replay into the local viewport, or an initial batch of page presses. Also accepts
     * a *late* answer after [replayBufferedLocally]: a TUI answer switches the rest of the
     * gesture to pages (the optimistically replayed pixels already scrolled locally, which on
     * an alternate screen moves nothing), a shell answer just confirms the local route. No-op
     * action when nothing was pending (gesture already finished/reset).
     */
    fun resolve(tuiActive: Boolean, pagePx: Float, firstPagePx: Float = pagePx): Action {
        if (route == Route.LOCAL && optimisticLocal) {
            optimisticLocal = false
            if (tuiActive) route = Route.TUI
            return Action.Pages(up = true, count = 0)
        }
        if (route != Route.PENDING) return Action.Pages(up = true, count = 0)
        val pending = bufferedPx
        bufferedPx = 0f
        return if (tuiActive) {
            route = Route.TUI
            emitPages(pending, pagePx, firstPagePx)
        } else {
            route = Route.LOCAL
            Action.Local(pending)
        }
    }

    /**
     * Optimistic timeout: the routing answer has not arrived within the caller's slop window, so
     * replay the buffered deltas into the local scroll now instead of freezing the gesture. The
     * route becomes LOCAL but stays open to a late [resolve] (see there).
     */
    fun replayBufferedLocally(): Action {
        if (route != Route.PENDING) return Action.Pages(up = true, count = 0)
        val pending = bufferedPx
        bufferedPx = 0f
        route = Route.LOCAL
        optimisticLocal = true
        return Action.Local(pending)
    }

    /**
     * Gesture finished (the caller calls this after a quiet gap, never mid-fling): flush any
     * accumulated sub-page remainder as one page press in its direction instead of dropping it,
     * then return to idle. A still-pending gesture replays its buffered pixels locally; a local
     * gesture just resets. Capped burst carry-over above a whole page flushes through the normal
     * [emitPages] path first.
     */
    fun finish(pagePx: Float, firstPagePx: Float = pagePx): Action {
        val action = when (route) {
            Route.IDLE -> Action.Pages(up = true, count = 0)
            Route.PENDING -> Action.Local(bufferedPx)
            Route.LOCAL -> Action.Pages(up = true, count = 0)
            Route.TUI -> {
                // Drain every capped burst still carried over (the caller repeats the
                // page key count times); one capped emit would drop the rest at reset.
                var drainedPages = 0
                var drainedUp = true
                while (true) {
                    val emitted = emitPages(0f, pagePx, firstPagePx)
                    if (emitted !is Action.Pages || emitted.count == 0) break
                    if (drainedPages == 0) drainedUp = emitted.up
                    drainedPages += emitted.count
                }
                if (drainedPages > 0) {
                    Action.Pages(up = drainedUp, count = drainedPages)
                } else if (kotlin.math.abs(pageRemainderPx) >= firstPagePx.coerceAtLeast(1f)) {
                    Action.Pages(up = pageRemainderPx > 0f, count = 1)
                } else {
                    Action.Pages(up = true, count = 0)
                }
            }
        }
        reset()
        return action
    }

    /** Resolution failure or session switch: back to square one, buffered state dropped. */
    fun reset() {
        route = Route.IDLE
        bufferedPx = 0f
        pageRemainderPx = 0f
        optimisticLocal = false
        firstPageEmitted = false
    }

    private fun emitPages(deltaPx: Float, pagePx: Float, firstPagePx: Float = pagePx): Action {
        val effectivePagePx = pagePx.coerceAtLeast(1f)
        val effectiveFirstPagePx = firstPagePx.coerceIn(1f, effectivePagePx)
        pageRemainderPx += deltaPx
        var pages = 0
        while (true) {
            val threshold = if (firstPageEmitted) effectivePagePx else effectiveFirstPagePx
            when {
                pageRemainderPx >= threshold -> {
                    pageRemainderPx -= threshold
                    pages++
                    firstPageEmitted = true
                }
                pageRemainderPx <= -threshold -> {
                    pageRemainderPx += threshold
                    pages--
                    firstPageEmitted = true
                }
                else -> break
            }
        }
        // Cap only this event's emission; un-emitted pages stay in the remainder and are
        // carried into subsequent deltas instead of being dropped (a hard fling that should
        // page 10 screens must eventually page 10, just not in one burst).
        val emit = pages.coerceIn(-MAX_PAGES_PER_EVENT, MAX_PAGES_PER_EVENT)
        pageRemainderPx += (pages - emit) * effectivePagePx
        return when {
            emit > 0 -> Action.Pages(up = true, count = emit)
            emit < 0 -> Action.Pages(up = false, count = -emit)
            else -> Action.Pages(up = true, count = 0)
        }
    }

    private companion object {
        /** A single event never emits a burst that could blow past the target in the TUI. */
        const val MAX_PAGES_PER_EVENT = 3
    }
}

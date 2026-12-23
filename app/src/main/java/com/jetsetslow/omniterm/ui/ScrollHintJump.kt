package com.jetsetslow.omniterm.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.layout.LazyLayoutScrollScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.withSign

/**
 * A "More below / More above / More left / More right" label as it is on screen now, in [box]. [toEnd]
 * says whether what it announces lies towards the end of the content, [ownStrip] whether the label is in
 * the strip kept for the labels rather than over the content.
 */
internal class ScrollHint(val toEnd: Boolean, private val box: Rect, val ownStrip: Boolean) {
    /** Whether a tap at [position] in a scroller of [size] is one on this label. */
    fun isAt(position: Offset, size: IntSize, horizontal: Boolean, comfortable: Float): Boolean = when {
        !ownStrip -> box.contains(position)
        // A lone arrow is hard to hit. It takes more of the strip, which has nothing else in it.
        horizontal -> position.x >= box.left && position.x < box.right
        else -> {
            val width = maxOf(box.width, minOf(comfortable, size.width / 2f))
            position.y >= box.top && if (box.left == 0f) position.x < width else position.x >= size.width - width
        }
    }

    /**
     * Whether [position] is in the strip kept for this label, of which the label fills only a part:
     * a drag there must scroll like one on the content the strip stands beside.
     */
    fun isInStrip(position: Offset, horizontal: Boolean, reversed: Boolean): Boolean = ownStrip && when {
        !horizontal -> position.y >= box.top
        reversed -> position.x <= box.right
        else -> position.x >= box.left
    }
}

/** How a kind of scroller gets to its very top or very end. Everything here happens within one frame. */
internal abstract class ScrollEdges(val state: ScrollableState) {
    /** Where the scroller is, to see whether it still moves. */
    abstract fun place(): Any

    /** Shows the very end (or top) now. */
    abstract fun ScrollScope.show(toEnd: Boolean)

    /** Goes to at most about a screen from the end (or top) and says how far it still is, signed. */
    abstract fun ScrollScope.approach(toEnd: Boolean): Float
}

internal class ScrollStateEdges(private val scroll: ScrollState) : ScrollEdges(scroll) {
    private fun left(toEnd: Boolean) = when {
        !toEnd -> -scroll.value
        scroll.maxValue == Int.MAX_VALUE -> 0 // Not laid out yet.
        else -> scroll.maxValue - scroll.value
    }

    override fun place(): Any = scroll.value

    override fun ScrollScope.show(toEnd: Boolean) {
        scrollBy(left(toEnd).toFloat())
    }

    override fun ScrollScope.approach(toEnd: Boolean): Float {
        val left = left(toEnd)
        val skip = abs(left) - scroll.viewportSize
        if (skip > 0) scrollBy(skip.toFloat().withSign(left))
        return left(toEnd).toFloat()
    }
}

/** For a lazy list or grid, whose length is only known where it has been laid out. */
internal class LazyEdges(
    state: ScrollableState,
    private val page: () -> Int,
    private val at: () -> Pair<Int, Int>,
    private val items: (ScrollScope) -> LazyLayoutScrollScope,
) : ScrollEdges(state) {
    override fun place(): Any = at()

    override fun ScrollScope.show(toEnd: Boolean) {
        val items = items(this)
        if (!toEnd) {
            if (state.canScrollBackward) items.snapToItem(0, 0)
        } else if (state.canScrollForward && items.itemCount > 0) {
            items.snapToItem(items.itemCount - 1, 0)
            // A last item taller than the screen shows its top now: on to its bottom and the padding after it.
            while (state.canScrollForward && scrollBy(PAST_ANY_ITEM) > 0f) Unit
        }
    }

    override fun ScrollScope.approach(toEnd: Boolean): Float {
        val items = items(this)
        val (index, offset) = at()
        fun startInSight() = index in items.firstVisibleItemIndex..items.lastVisibleItemIndex
        // From the edge back towards where the user was, over real items: their heights cannot be guessed.
        show(toEnd)
        var back = if (startInSight()) 0f else scrollBy(if (toEnd) -page().toFloat() else page().toFloat())
        if (startInSight()) back += scrollBy(items.calculateDistanceTo(index, offset).toFloat())
        return -back
    }

    private companion object {
        const val PAST_ANY_ITEM = 1_000_000f
    }
}

internal fun scrollEdges(state: LazyListState): ScrollEdges = LazyEdges(
    state,
    page = { state.layoutInfo.run { viewportEndOffset - viewportStartOffset } },
    at = { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset },
    items = { LazyLayoutScrollScope(state, it) },
)

internal fun scrollEdges(state: LazyGridState): ScrollEdges = LazyEdges(
    state,
    page = { state.layoutInfo.run { viewportEndOffset - viewportStartOffset } },
    at = { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset },
    items = { LazyLayoutScrollScope(state, it) },
)

/** Moves a scroller for its labels: one movement at a time, and a finger on the scroller ends it. */
internal class ScrollHintMover(private val scope: CoroutineScope, private val edges: ScrollEdges, private val fling: FlingBehavior) {
    private var moving: Job? = null

    fun stop() {
        moving?.cancel()
    }

    // As the user's own scrolling, so that output being followed does not pull it elsewhere on the way.
    private fun move(block: suspend ScrollScope.() -> Unit) {
        stop()
        moving = scope.launch { edges.state.scroll(MutatePriority.UserInput, block) }
    }

    /**
     * To the very end or top: at once to about a screen from it, then smoothly. The animation takes no
     * time where the system's animations are off, as every Compose animation does.
     */
    fun jump(toEnd: Boolean) = move {
        with(edges) {
            val left = approach(toEnd)
            var done = 0f
            animate(0f, left, animationSpec = tween(JUMP_MILLIS)) { at, _ -> done += scrollBy(at - done) }
            // Output may have arrived on the way. Done once two frames bring no more of it: whoever follows the
            // output has then seen that this is the end, or that it is not.
            var place: Any? = null
            var still = 0
            while (still < 2) {
                show(toEnd)
                val now = place()
                still = if (now == place) still + 1 else 0
                place = now
                withFrameNanos { }
            }
        }
    }

    /** Follows a finger: each of [moves], then a fling at the speed [release] gives. */
    fun drag(moves: Channel<Float>, release: () -> Float) = move {
        for (move in moves) scrollBy(move)
        with(fling) { performFling(release()) }
    }

    private companion object {
        const val JUMP_MILLIS = 300
    }
}

@Composable
internal fun rememberScrollHintMover(edges: ScrollEdges): ScrollHintMover {
    val scope = rememberSafeCoroutineScope("Scroll to the end")
    val fling = ScrollableDefaults.flingBehavior()
    return remember(edges.state, scope, fling) { ScrollHintMover(scope, edges, fling) }
}

/**
 * A tap on one of the [drawn] labels goes all the way there. Only the tap is taken: a press
 * that moves or lasts is left to what lies under the label, as if the label were not there. The strip
 * lies outside the scroller, though, so a drag that starts on a label there is followed here.
 */
internal fun Modifier.scrollHintTaps(
    mover: ScrollHintMover,
    horizontal: Boolean,
    reversed: Boolean,
    drawn: List<ScrollHint>,
): Modifier = pointerInput(mover, horizontal, reversed, drawn) {
    val comfortable = 48.dp.toPx()
    awaitEachGesture {
        // Before the content sees it, which must not take the same tap.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        mover.stop()
        if (down.isConsumed) return@awaitEachGesture
        val hint = drawn.lastOrNull { it.isAt(down.position, size, horizontal, comfortable) }
        // The strip lies outside the scroller, so a drag on any part of it, not only on the words,
        // is followed here; a tap beside them still is not one on the label.
        val strip = drawn.firstOrNull { it.isInStrip(down.position, horizontal, reversed) }
        if (hint == null && strip == null) return@awaitEachGesture
        var travel: Offset
        do {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
            if (change == null || change.id != down.id || change.isConsumed) return@awaitEachGesture
            travel = change.position - down.position
            val moved = travel.getDistance() > viewConfiguration.touchSlop
            if (!change.pressed) {
                if (hint != null && !moved && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                    change.consume()
                    mover.jump(hint.toEnd)
                }
                return@awaitEachGesture
            }
        } while (!moved)
        val along = if (horizontal) travel.x else travel.y
        val across = if (horizontal) travel.y else travel.x
        if ((hint ?: strip)?.ownStrip == true && abs(along) > abs(across)) dragFrom(down, along.sign, mover, horizontal, reversed)
    }
}

private suspend fun AwaitPointerEventScope.dragFrom(
    down: PointerInputChange,
    direction: Float,
    mover: ScrollHintMover,
    horizontal: Boolean,
    reversed: Boolean,
) {
    val towardsEnd = if (reversed) 1f else -1f
    fun along(position: Offset) = if (horizontal) position.x else position.y
    val tracker = VelocityTracker().apply { addPointerInputChange(down) }
    var moves: Channel<Float>? = null
    var speed = 0f
    try {
        var last = along(down.position) + viewConfiguration.touchSlop * direction
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
            if (change == null || change.isConsumed) break
            tracker.addPointerInputChange(change)
            if (!change.pressed) {
                val most = viewConfiguration.maximumFlingVelocity
                val velocity = tracker.calculateVelocity(Velocity(most, most))
                speed = (if (horizontal) velocity.x else velocity.y) * towardsEnd
                break
            }
            // Only once it is clear that nobody else follows this finger.
            val follow = moves ?: Channel<Float>(Channel.UNLIMITED).also { moves = it; mover.drag(it) { speed } }
            follow.trySend((along(change.position) - last) * towardsEnd)
            last = along(change.position)
            change.consume()
        }
    } finally {
        moves?.close()
    }
}

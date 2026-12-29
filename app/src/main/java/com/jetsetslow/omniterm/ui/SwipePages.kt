package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.TabIndicatorScope
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

// Swiping between tabs, for every screen at once. The old gesture waited for 96 dp of travel and then
// switched the tab in a single frame: nothing moved under the finger, and a tapped tab's page cut in
// the same way. Now the finger drags the page (a HorizontalPager), past a screen's first or last
// subtab it drags the whole screen, and on release both settle on the page the swipe chose. One
// gesture, on the screen area, does both, so a single swipe carries on from the last subtab into the
// next screen, and any element that takes a drag itself (a list, a text field, a scrolling row)
// keeps it.

/** The line under a [SubtabRow]'s tabs. */
internal const val SUBTAB_INDICATOR_TAG = "subtabs.indicator"

/** A fling faster than this goes to the next page or screen however short it was (Pager's own threshold). */
internal val SwipeFlingVelocity: Dp = 400.dp

/** The swipe state of the screen area: how far a swipe has carried the screen shown, and its subtabs. */
@Stable
class SwipeMotion internal constructor(private val scope: CoroutineScope) {
    /**
     * How far a swipe has carried the whole screen, in px; negative is towards the next screen. In a
     * right-to-left layout the next screen is on the left, so there negative is to the right.
     */
    var screenOffset by mutableFloatStateOf(0f)
        internal set

    /**
     * The layout is right to left: the next subtab and screen are on the left, so a finger moving
     * right goes towards them. [drag] and [release] take the finger's own direction.
     */
    internal var rtl = false

    /** The swipe that left a screen, while the next one slides in. */
    internal var commit by mutableStateOf<SwipeCommit?>(null)

    /** The subtabs of the screen shown, if it has any. */
    internal var pages: SubtabPages? = null

    /** The screen shown, as [ScreenSwipeHost] last composed it. */
    internal var current: Any? = null

    /** The screen a swipe towards the next ([forward]) or previous one goes to, or null at the ends. */
    internal var screenTarget: (forward: Boolean) -> Any? = { null }

    /** Moves to [screenTarget]. */
    internal var leaveScreen: (forward: Boolean) -> Unit = {}

    private var settling: Job? = null

    internal fun startDrag() {
        settling?.cancel()
        settling = null
        pages?.stop(scope)
    }

    /** The finger moved [dx] px (right is positive) across a screen [width] px wide. */
    internal fun drag(dx: Float, width: Int) {
        var rest = if (rtl) -dx else dx
        val offset = screenOffset
        if (offset != 0f) {
            // The screen is out: bring it back before the pages move again.
            val moved = offset + rest
            if ((offset < 0f && moved < 0f) || (offset > 0f && moved > 0f)) {
                screenOffset = moved.coerceIn(-width.toFloat(), width.toFloat())
                return
            }
            screenOffset = 0f
            rest = moved
        }
        if (rest == 0f) return
        pages?.let { rest = it.dragBy(rest) }
        if (rest != 0f && screenTarget(rest < 0f) != null) {
            screenOffset = rest.coerceIn(-width.toFloat(), width.toFloat())
        }
    }

    /** The finger lifted, moving at [fingerVelocityX] px/s; a fling is faster than [flingVelocity]. */
    internal fun release(fingerVelocityX: Float, width: Int, flingVelocity: Float) {
        val velocityX = if (rtl) -fingerVelocityX else fingerVelocityX
        val offset = screenOffset
        if (offset == 0f) {
            pages?.settle(scope, velocityX, flingVelocity)
            return
        }
        val forward = offset < 0f
        val flung = abs(velocityX) > flingVelocity && (velocityX < 0f) == forward
        val target = screenTarget(forward)
        if (target != null && (flung || abs(offset) > width / 2f)) {
            // The screen leaves from where the finger let go of it; [ScreenSwipeHost] slides the next one in beside it.
            commit = SwipeCommit(from = current, to = target, forward = forward, offset = offset)
            leaveScreen(forward)
        } else {
            settling = scope.launch {
                animate(offset, 0f, animationSpec = OmniMotion.settleAfterRelease()) { value, _ -> screenOffset = value }
            }
        }
    }
}

/** A swipe that moved from screen [from] to [to], let go of at [offset] px. */
internal data class SwipeCommit(val from: Any?, val to: Any?, val forward: Boolean, val offset: Float)

/** The screen area's swipe state, for the subtabs of the screen shown to join. */
val LocalSwipeMotion = staticCompositionLocalOf<SwipeMotion?> { null }

@Composable
fun rememberSwipeMotion(): SwipeMotion {
    val scope = rememberSafeCoroutineScope("SwipePages")
    return remember(scope) { SwipeMotion(scope) }
}

/**
 * The swipe between tabs: a horizontal drag moves [motion]'s subtab pages with the finger, and the
 * whole screen past the first or last one; the release settles them. A drag something inside takes
 * (a list, a text field, a scrolling row) stays that element's.
 */
fun Modifier.swipeTabs(motion: SwipeMotion): Modifier = pointerInput(motion) {
    val tracker = VelocityTracker()
    val fling = SwipeFlingVelocity.toPx()
    detectHorizontalDragGestures(
        onDragStart = {
            tracker.resetTracking()
            motion.startDrag()
        },
        onDragEnd = { motion.release(tracker.calculateVelocity().x, size.width, fling) },
        onDragCancel = { motion.release(0f, size.width, fling) },
    ) { change, dx ->
        tracker.addPointerInputChange(change)
        motion.drag(dx, size.width)
    }
}

/**
 * The screen area: shows [target]'s [content] and moves between screens. A swipe slides the next
 * screen in beside the one the finger let go of and settles it; any other change (a bottom-bar tap,
 * opening a tool) fades through.
 *
 * Each screen keeps its saved UI state (list and scroll positions, expanded rows, typed filters)
 * while it is off screen, as a back stack entry does: Back, or a tab tapped again, returns to it
 * where the user left it instead of scrolled to the top. A screen [keep] no longer wants is
 * forgotten once it has left, so a screen popped by Back opens fresh the next time.
 *
 * The state is kept under the screen's name, not the enum constant: Compose mixes the key's hash
 * into the key of each saved value, and a constant's hash is another one in each process, so after
 * a restart nothing saved in a screen was found again.
 */
@Composable
fun <T : Enum<*>> ScreenSwipeHost(
    target: T,
    motion: SwipeMotion,
    modifier: Modifier = Modifier,
    keep: (T) -> Boolean = { true },
    content: @Composable (T) -> Unit,
) {
    val states = rememberSaveableStateHolder()
    val saved = remember { mutableSetOf<T>() }
    SafeLaunchedEffect(target) {
        saved.filter { it != target && !keep(it) }.forEach { screen ->
            states.removeState(screen.name)
            saved.remove(screen)
        }
    }
    if (motion.current != target) {
        // The pages registered belonged to the screen being left, and the offset is the leaving
        // screen's (it keeps it, as [SwipeCommit.offset]) until this composition makes it leave.
        motion.current = target
        motion.pages = null
        motion.screenOffset = 0f
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    motion.rtl = rtl
    // Offsets are towards the next screen; on screen, the next one is on the left in right to left.
    val onScreen = if (rtl) -1f else 1f
    val screens = updateTransition(target, label = "screen")
    SafeLaunchedEffect(screens.currentState, screens.targetState) {
        if (screens.currentState == screens.targetState) motion.commit = null
    }
    screens.AnimatedContent(
        modifier = modifier.clipToBounds(),
        transitionSpec = {
            val swipe = motion.commit?.takeIf { it.from == initialState && it.to == targetState }
            if (swipe != null) {
                val spec = OmniMotion.settleAfterRelease<IntOffset>()
                val offset = (swipe.offset * onScreen).roundToInt()
                // The new screen comes in from the side the swipe pointed at: the right for the next
                // screen, the left in right to left.
                val fromRight = swipe.forward != rtl
                (
                    slideInHorizontally(spec) { full -> (if (fromRight) full else -full) + offset } togetherWith
                        slideOutHorizontally(spec) { full -> (if (fromRight) -full else full) - offset }
                    ) using null
            } else {
                (fadeIn(OmniMotion.fadeIn()) togetherWith fadeOut(OmniMotion.fadeOut())) using null
            }
        },
        contentKey = { it },
    ) { screen ->
        val visibility = transition
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationX = onScreen * when {
                    // Leaving by a swipe: it slides on from where the finger let go of it.
                    visibility.targetState == EnterExitState.PostExit ->
                        motion.commit?.takeIf { it.from == screen && it.to == screens.targetState }?.offset ?: 0f
                    screen == screens.targetState -> motion.screenOffset
                    else -> 0f
                }
            },
        ) {
            saved.add(screen)
            states.SaveableStateProvider(screen.name) { content(screen) }
        }
    }
}

/**
 * A screen's subtabs, whose selected one the view model keeps. The pages follow the finger while a
 * swipe moves them and [selected] once it is changed another way (a tab tap, the app moving there).
 */
@Stable
class SubtabPages internal constructor(internal val pager: PagerState) {
    /** The view model's selected subtab. */
    var selected by mutableIntStateOf(pager.currentPage)
        internal set

    internal var onSelect: (Int) -> Unit = {}

    /** The pages' opacity during a fade-through. */
    internal var alpha by mutableFloatStateOf(1f)
        private set

    /** The page a released swipe is settling on, which [selected] already names. */
    private var settlingTo = -1
    private var following: Job? = null

    private val lastPage: Int get() = max(pager.pageCount - 1, 0)

    /** Moves the pages with a finger that moved [dx] px; returns what they could not take, past the first or last. */
    internal fun dragBy(dx: Float): Float = dx + pager.dispatchRawDelta(-dx)

    internal fun stop(scope: CoroutineScope) {
        following?.cancel()
        // Undispatched, so a page still settling stops before the finger's first move.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { pager.stopScroll(MutatePriority.UserInput) }
    }

    /**
     * A swipe let go at [velocityX] px/s (negative is towards the next page): settle on the nearer
     * page, or the next one a fling points at.
     */
    internal fun settle(scope: CoroutineScope, velocityX: Float, flingVelocity: Float) {
        val position = pager.currentPage + pager.currentPageOffsetFraction
        val target = when {
            velocityX < -flingVelocity -> floor(position).toInt() + 1
            velocityX > flingVelocity -> ceil(position).toInt() - 1
            else -> position.roundToInt()
        }.coerceIn(0, lastPage)
        if (target != selected) onSelect(target)
        if (position == target.toFloat()) return
        settlingTo = target
        scope.launch {
            try {
                pager.animateScrollToPage(target, animationSpec = OmniMotion.settleAfterRelease())
            } finally {
                if (settlingTo == target) settlingTo = -1
            }
        }
    }

    /** [selected] changed another way: the next or previous page slides in, a farther one fades through. */
    internal suspend fun follow(selected: Int) {
        val page = selected.coerceIn(0, lastPage)
        if (page == settlingTo) return
        val position = pager.currentPage + pager.currentPageOffsetFraction
        if (position == page.toFloat()) return
        following = currentCoroutineContext()[Job]
        try {
            if (abs(page - position) <= 1f) {
                pager.animateScrollToPage(page, animationSpec = OmniMotion.settleAfterTap())
            } else {
                fadeThrough(page)
            }
        } finally {
            alpha = 1f
            following = null
        }
    }

    // No sliding past every page between: the pages fade out, jump to the target, and fade in.
    private suspend fun fadeThrough(page: Int) {
        animate(1f, 0f, animationSpec = OmniMotion.fadeOut()) { value, _ -> alpha = value }
        pager.scrollToPage(page)
        animate(0f, 1f, animationSpec = OmniMotion.fadeIn(delayMillis = 0)) { value, _ -> alpha = value }
    }
}

/**
 * The subtabs of a screen: [selected] is the view model's, which [onSelect] changes. The screen
 * area's swipe ([swipeTabs]) moves these pages while the screen is shown, unless they are not [swiped]:
 * an editor's tabs, which move on a tap only and leave the swipe to the screen beneath.
 */
@Composable
fun rememberSubtabPages(selected: Int, pageCount: Int, swiped: Boolean = true, onSelect: (Int) -> Unit): SubtabPages {
    val pager = rememberPagerState(initialPage = selected.coerceIn(0, max(pageCount - 1, 0))) { pageCount }
    val pages = remember(pager) { SubtabPages(pager) }
    pages.onSelect = onSelect
    if (pages.selected != selected) pages.selected = selected
    SafeLaunchedEffect(pages, selected) { pages.follow(selected) }
    val motion = LocalSwipeMotion.current.takeIf { swiped }
    DisposableEffect(motion, pages) {
        motion?.pages = pages
        onDispose { if (motion?.pages === pages) motion.pages = null }
    }
    return pages
}

/** The subtab pages; [page] draws one. Only the screen's swipe moves them, so one drag can go on into the next screen. */
@Composable
fun SubtabPager(pages: SubtabPages, modifier: Modifier = Modifier, page: @Composable (index: Int) -> Unit) {
    HorizontalPager(
        state = pages.pager,
        modifier = modifier.graphicsLayer { alpha = pages.alpha },
        userScrollEnabled = false,
        verticalAlignment = Alignment.Top,
    ) { index ->
        // The pager keeps a page whose field has the focus, so the keyboard would go on typing out of sight.
        val focusManager = LocalFocusManager.current
        var focused by remember { mutableStateOf(false) }
        if (focused && pages.selected != index) SafeLaunchedEffect(Unit) { if (focused) focusManager.clearFocus() }
        Box(Modifier.onFocusChanged { focused = it.hasFocus }, propagateMinConstraints = true) { page(index) }
    }
}

/** Space beside a tab's label: none while the tabs share the row's width, some once each is only as wide as its label. */
internal val LocalSubtabLabelInset = compositionLocalOf { 0.dp }

/** A subtab's name on one line, with the room beside it the row asks for. */
@Composable
internal fun SubtabLabel(text: String) {
    Text(
        text,
        fontSize = OmniTextSize.Dense,
        maxLines = 1,
        modifier = Modifier.padding(horizontal = LocalSubtabLabelInset.current, vertical = 8.dp),
    )
}

/**
 * The tab row over [pages]: Material's primary tab row ([scrollable] for many tabs), with its
 * indicator under the pages as they move rather than jumping when a swipe ends. With
 * [scrollableWhenOverflow] the row stays the equal-width primary row and only scrolls when a
 * measured tab is wider than its equal share of the row, so a label cannot fit on one line.
 */
@Composable
fun SubtabRow(
    pages: SubtabPages,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    scrollableWhenOverflow: Boolean = false,
    edgePadding: Dp = TabRowDefaults.ScrollableTabRowEdgeStartPadding,
    containerColor: Color = TabRowDefaults.primaryContainerColor,
    tabs: @Composable () -> Unit,
) {
    val selected = pages.selected.coerceIn(0, max(pages.pager.pageCount - 1, 0))
    // Material's own placement (tabIndicatorOffset by index): correctly accounts for edge
    // padding and scroll position. The previous hand-rolled tabIndicatorLayout double-counted
    // the row's offset, leaving the line flush to the selected tab's right edge instead of
    // centred under its label. It animates on selection change; during a swipe it follows
    // the pager's settle target rather than the finger — the accepted trade for alignment.
    val indicator: @Composable TabIndicatorScope.() -> Unit = {
        TabRowDefaults.PrimaryIndicator(
            modifier = Modifier.tabIndicatorOffset(selected, matchContentSize = true).testTag(SUBTAB_INDICATOR_TAG),
            width = Dp.Unspecified,
        )
    }
    val contentOverflows = if (scrollableWhenOverflow) tabsOverflow(tabs) else false
    if (scrollable || (scrollableWhenOverflow && contentOverflows)) {
        // Tabs as wide as their label (Material's 90 dp minimum pushed the last of five off a
        // phone's edge), and an arrow wherever more of them are out of sight.
        val scroll = rememberScrollState()
        PrimaryScrollableTabRow(
            selectedTabIndex = selected,
            modifier = modifier.scrollOverflowIndicators(scroll, horizontal = true, arrowStrip = true),
            scrollState = scroll,
            minTabWidth = 0.dp,
            containerColor = containerColor,
            edgePadding = edgePadding,
            indicator = indicator,
            tabs = { CompositionLocalProvider(LocalSubtabLabelInset provides 10.dp, content = tabs) },
        )
    } else {
        PrimaryTabRow(selectedTabIndex = selected, modifier = modifier, containerColor = containerColor, indicator = indicator, tabs = tabs)
    }
}

/**
 * Measures [tabs] at the width each asks for against an equal share of the row, and says whether
 * any is wider: the row then scrolls instead of splitting a name. They are never placed, and the
 * clearing semantics keep them out of the merged tree.
 */
@Composable
internal fun tabsOverflow(tabs: @Composable () -> Unit): Boolean {
    var overflows by remember { mutableStateOf(false) }
    Layout(
        content = tabs,
        modifier = Modifier.clearAndSetSemantics { },
        measurePolicy = { measurables, constraints ->
            val share = if (measurables.isEmpty() || constraints.maxWidth == Constraints.Infinity) {
                Int.MAX_VALUE
            } else {
                constraints.maxWidth / measurables.size
            }
            val wider = measurables.any { measurable ->
                measurable.measure(Constraints(maxWidth = Constraints.Infinity, maxHeight = constraints.maxHeight)).width > share
            }
            if (wider != overflows) overflows = wider
            layout(0, 0) { }
        },
    )
    return overflows
}

package com.jetsetslow.omniterm.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset

/**
 * The app's motion: one duration and curve per kind of change, so pages, tabs and lists move alike
 * everywhere. Removing animations in the system settings makes all of them instant (Compose follows
 * the system's animator scale).
 */
object OmniMotion {
    /** Material's standard curve: a tap's change, which starts at once and eases to a stop. */
    val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Continues a moving finger: fast at first, then settles. */
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Something leaving. */
    val Accelerate = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    /** Something arriving. */
    val Decelerate = CubicBezierEasing(0f, 0f, 0f, 1f)

    /** Something leaving for good: a sheet or dialog closing. */
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** A press, a toggle, a colour change. */
    const val PRESS_MS = 100

    /** A page or tab change: the settle after a swipe, and the slide after a tap. */
    const val PAGE_MS = 300

    /** Something opening or closing in place (a bar, a section, a chip's selection). */
    const val EXPAND_MS = 200

    /** A sheet or dialog arriving, and leaving. */
    const val SHEET_ENTER_MS = 400
    const val SHEET_EXIT_MS = 200

    /** What every change becomes when the system's animations are reduced: a short crossfade. */
    const val REDUCED_MS = 120

    /** A live metric's bar easing to its new width (numbers never tween). */
    const val METRIC_MS = 200

    /** Fade-through: the old content fades out, then the new one fades in. */
    const val FADE_OUT_MS = 90
    const val FADE_IN_MS = 210

    /** A swiped page or screen settling where the finger sent it. */
    fun <T> settleAfterRelease(): FiniteAnimationSpec<T> = tween(PAGE_MS, easing = EmphasizedDecelerate)

    /** A tapped tab's page sliding in. */
    fun <T> settleAfterTap(): FiniteAnimationSpec<T> = tween(PAGE_MS, easing = Standard)

    /** Fade-through, old content (a jump across several tabs, a bottom-bar destination). */
    fun <T> fadeOut(): FiniteAnimationSpec<T> = tween(FADE_OUT_MS, easing = Accelerate)

    /** Fade-through, new content: starts once the old one is gone. */
    fun <T> fadeIn(delayMillis: Int = FADE_OUT_MS): FiniteAnimationSpec<T> =
        tween(FADE_IN_MS, delayMillis = delayMillis, easing = Decelerate)

    /** A press or toggle's colour and opacity. */
    fun <T> press(): FiniteAnimationSpec<T> = tween(PRESS_MS, easing = Standard)

    /** Expanding or collapsing in place. */
    fun <T> expand(): FiniteAnimationSpec<T> = tween(EXPAND_MS, easing = Standard)

    /** A sheet or dialog arriving. */
    fun <T> sheetEnter(): FiniteAnimationSpec<T> = tween(SHEET_ENTER_MS, easing = EmphasizedDecelerate)

    /** A sheet or dialog leaving. */
    fun <T> sheetExit(): FiniteAnimationSpec<T> = tween(SHEET_EXIT_MS, easing = EmphasizedAccelerate)

    /** A metric bar's width. */
    fun <T> metric(): FiniteAnimationSpec<T> = tween(METRIC_MS, easing = Standard)

    /** Opacity and colour: no bounce. */
    fun <T> effects(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1600f)

    /** A list item moving to its new place (a re-sort, an insert, a removal). */
    val listPlacement: FiniteAnimationSpec<IntOffset> =
        spring(dampingRatio = 0.9f, stiffness = 700f, visibilityThreshold = IntOffset.VisibilityThreshold)
}

package com.jetsetslow.omniterm

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The app's motion keeps the motion table's durations and curves: pages settle in 300 ms on
 * emphasized decelerate after a swipe and on the standard curve after a tap, a fade-through is 90 ms
 * out and 210 ms in, a bar opens in 200 ms, and list items move on a 0.9 / 700 spring.
 */
class OmniMotionTest {

    private fun assertCurve(name: String, expected: Easing, actual: Easing) {
        for (step in 0..20) {
            val x = step / 20f
            assertEquals("$name at $x", expected.transform(x), actual.transform(x), 0.0005f)
        }
    }

    private fun tween(spec: Any): TweenSpec<*> = spec as TweenSpec<*>

    @Test
    fun pagesSettleFastThenSlowAfterASwipeAndOnTheStandardCurveAfterATap() {
        val release = tween(OmniMotion.settleAfterRelease<Float>())
        assertEquals(300, release.durationMillis)
        assertEquals(0, release.delay)
        assertCurve("after a swipe", CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f), release.easing)

        val tap = tween(OmniMotion.settleAfterTap<Float>())
        assertEquals(300, tap.durationMillis)
        assertCurve("after a tap", CubicBezierEasing(0.2f, 0f, 0f, 1f), tap.easing)
    }

    @Test
    fun aFadeThroughIsNinetyMillisecondsOutThenTwoHundredTenIn() {
        val out = tween(OmniMotion.fadeOut<Float>())
        assertEquals(90, out.durationMillis)
        assertCurve("fading out", CubicBezierEasing(0.3f, 0f, 1f, 1f), out.easing)

        val inSpec = tween(OmniMotion.fadeIn<Float>())
        assertEquals(210, inSpec.durationMillis)
        assertEquals("the new content waits for the old to go", 90, inSpec.delay)
        assertCurve("fading in", CubicBezierEasing(0f, 0f, 0f, 1f), inSpec.easing)
    }

    @Test
    fun barsOpenInTwoHundredMillisecondsAndListItemsMoveOnTheSpatialSpring() {
        assertEquals(200, OmniMotion.EXPAND_MS)
        val placement = OmniMotion.listPlacement as SpringSpec<*>
        assertEquals(0.9f, placement.dampingRatio, 0f)
        assertEquals(700f, placement.stiffness, 0f)
        val effects = OmniMotion.effects<Float>() as SpringSpec<*>
        assertEquals("no bounce on opacity or colour", 1f, effects.dampingRatio, 0f)
        assertEquals(1600f, effects.stiffness, 0f)
    }
}
